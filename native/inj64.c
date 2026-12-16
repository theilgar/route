#define _GNU_SOURCE
#include <dirent.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/ptrace.h>
#include <sys/stat.h>
#include <sys/uio.h>
#include <sys/wait.h>
#include <unistd.h>

#ifndef NT_PRSTATUS
#define NT_PRSTATUS 1
#endif
#ifndef NT_ARM_SYSTEM_CALL
#define NT_ARM_SYSTEM_CALL 0x404
#endif

typedef struct {
    uint64_t regs[31];
    uint64_t sp;
    uint64_t pc;
    uint64_t pstate;
} Arm64Regs;

static pid_t find_pid_by_name(const char* name) {
    DIR* d = opendir("/proc");
    if (!d) return -1;
    struct dirent* de;
    char path[128], buf[256];
    while ((de = readdir(d)) != NULL) {
        if (de->d_name[0] < '0' || de->d_name[0] > '9') continue;
        pid_t pid = (pid_t)atoi(de->d_name);
        if (pid <= 0) continue;
        snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
        int fd = open(path, O_RDONLY);
        if (fd < 0) continue;
        ssize_t n = read(fd, buf, sizeof(buf) - 1);
        close(fd);
        if (n > 0) {
            buf[n] = '\0';
            if (strcmp(buf, name) == 0) {
                closedir(d);
                return pid;
            }
        }
    }
    closedir(d);
    return -1;
}

static int find_remote_module_info(pid_t pid, const char* needle,
                                   uintptr_t* out_base, uintptr_t* out_exec_addr,
                                   char* out_path, size_t path_cap) {
    char mpath[128], line[512];
    snprintf(mpath, sizeof(mpath), "/proc/%d/maps", pid);
    FILE* f = fopen(mpath, "r");
    if (!f) return -1;
    *out_base = 0;
    if (out_exec_addr) *out_exec_addr = 0;
    if (out_path && path_cap > 0) out_path[0] = '\0';

    while (fgets(line, sizeof(line), f)) {
        uintptr_t start = 0, end = 0, offset = 0;
        char perms[8] = {0};
        char dev[16] = {0};
        unsigned long inode = 0;
        char mapped[256] = {0};
        int n = sscanf(line, "%lx-%lx %7s %lx %15s %lu %255s",
                       &start, &end, perms, &offset, dev, &inode, mapped);
        if (n >= 7) {
            size_t ml = strlen(mapped), nl = strlen(needle);
            if (ml >= nl && strcmp(mapped + ml - nl, needle) == 0) {
                if (*out_base == 0) {
                    *out_base = start - offset;
                    if (out_path && path_cap > 0) snprintf(out_path, path_cap, "%s", mapped);
                }
                if (out_exec_addr && *out_exec_addr == 0 && perms[2] == 'x') {
                    *out_exec_addr = start + 0x100;
                }
                if (*out_base && (!out_exec_addr || *out_exec_addr)) break;
            }
        }
    }
    fclose(f);
    return (*out_base != 0) ? 0 : -1;
}

static uintptr_t find_elf_symbol_offset(const char* elf_path, const char* sym_name) {
    int fd = open(elf_path, O_RDONLY);
    if (fd < 0) return 0;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size < (off_t)sizeof(Elf64_Ehdr)) {
        close(fd);
        return 0;
    }
    void* map = mmap(NULL, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (map == MAP_FAILED) return 0;

    const Elf64_Ehdr* eh = (const Elf64_Ehdr*)map;
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0 || eh->e_ident[EI_CLASS] != ELFCLASS64) {
        munmap(map, (size_t)st.st_size);
        return 0;
    }
    const Elf64_Phdr* ph = (const Elf64_Phdr*)((const uint8_t*)map + eh->e_phoff);
    uintptr_t min_vaddr = UINTPTR_MAX;
    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type == PT_LOAD && ph[i].p_vaddr < min_vaddr) {
            min_vaddr = ph[i].p_vaddr;
        }
    }
    if (min_vaddr == UINTPTR_MAX) min_vaddr = 0;

    const Elf64_Shdr* sh = (const Elf64_Shdr*)((const uint8_t*)map + eh->e_shoff);
    uintptr_t result = 0;
    for (int pass = 0; pass < 2 && result == 0; pass++) {
        Elf64_Word target_type = (pass == 0) ? SHT_DYNSYM : SHT_SYMTAB;
        for (int i = 0; i < eh->e_shnum; i++) {
            if (sh[i].sh_type != target_type || sh[i].sh_entsize == 0) continue;
            if (sh[i].sh_link >= eh->e_shnum) continue;
            const Elf64_Shdr* str_sh = &sh[sh[i].sh_link];
            const char* strtab = (const char*)map + str_sh->sh_offset;
            size_t count = sh[i].sh_size / sh[i].sh_entsize;
            const Elf64_Sym* syms = (const Elf64_Sym*)((const uint8_t*)map + sh[i].sh_offset);
            for (size_t j = 0; j < count; j++) {
                if (syms[j].st_value == 0 || syms[j].st_name >= str_sh->sh_size) continue;
                const char* sname = strtab + syms[j].st_name;
                if (strcmp(sname, sym_name) == 0) {
                    result = (uintptr_t)(syms[j].st_value - min_vaddr);
                    break;
                }
            }
            if (result != 0) break;
        }
    }
    munmap(map, (size_t)st.st_size);
    return result;
}

static int ptrace_read(pid_t pid, uintptr_t addr, void* buf, size_t len) {
    size_t off = 0;
    while (off < len) {
        errno = 0;
        long word = ptrace(PTRACE_PEEKDATA, pid, (void*)(addr + off), NULL);
        if (word == -1 && errno != 0) return -1;
        size_t chunk = (len - off >= sizeof(long)) ? sizeof(long) : (len - off);
        memcpy((uint8_t*)buf + off, &word, chunk);
        off += chunk;
    }
    return 0;
}

static int ptrace_write(pid_t pid, uintptr_t addr, const void* buf, size_t len) {
    size_t off = 0;
    while (off < len) {
        long word = 0;
        size_t chunk = (len - off >= sizeof(long)) ? sizeof(long) : (len - off);
        if (chunk < sizeof(long)) {
            errno = 0;
            word = ptrace(PTRACE_PEEKDATA, pid, (void*)(addr + off), NULL);
            if (word == -1 && errno != 0) return -1;
        }
        memcpy(&word, (const uint8_t*)buf + off, chunk);
        if (ptrace(PTRACE_POKEDATA, pid, (void*)(addr + off), (void*)word) != 0) return -1;
        off += chunk;
    }
    return 0;
}

static int get_regs(pid_t pid, Arm64Regs* r, int* sysno) {
    struct iovec iv = { r, sizeof(*r) };
    if (ptrace(PTRACE_GETREGSET, pid, (void*)NT_PRSTATUS, &iv) != 0) return -1;
    if (sysno) {
        struct iovec siv = { sysno, sizeof(*sysno) };
        if (ptrace(PTRACE_GETREGSET, pid, (void*)NT_ARM_SYSTEM_CALL, &siv) != 0) {
            *sysno = -1;
        }
    }
    return 0;
}

static int set_regs(pid_t pid, const Arm64Regs* r, int sysno) {
    int s = sysno;
    struct iovec siv = { &s, sizeof(s) };
    ptrace(PTRACE_SETREGSET, pid, (void*)NT_ARM_SYSTEM_CALL, &siv);
    struct iovec iv = { (void*)r, sizeof(*r) };
    return ptrace(PTRACE_SETREGSET, pid, (void*)NT_PRSTATUS, &iv);
}

static int remote_call(pid_t pid, const Arm64Regs* base_regs, uintptr_t fn_addr,
                       int nargs, const uint64_t* args, uint64_t* out_ret) {
    Arm64Regs r = *base_regs;
    for (int i = 0; i < nargs && i < 8; i++) {
        r.regs[i] = args[i];
    }
    r.regs[30] = 0; // LR = 0 traps cleanly with SIGSEGV at PC = 0 on ret
    r.pc = fn_addr;
    r.pstate &= ~(3ULL << 10); // Clear ARM64 PSTATE.BTYPE so BTI c on entry succeeds
    r.sp &= ~0xFULL;           // Ensure 16-byte stack alignment

    if (set_regs(pid, &r, -1) != 0) {
        fprintf(stderr, "set_regs failed: %s\n", strerror(errno));
        return -1;
    }

    int tries = 0;
    while (tries++ < 20) {
        if (ptrace(PTRACE_CONT, pid, NULL, NULL) != 0) {
            fprintf(stderr, "PTRACE_CONT failed: %s\n", strerror(errno));
            return -1;
        }
        int status = 0;
        if (waitpid(pid, &status, WUNTRACED) < 0) return -1;
        if (!WIFSTOPPED(status)) {
            fprintf(stderr, "Target exited/signaled unexpectedly: 0x%x\n", status);
            return -1;
        }
        int sig = WSTOPSIG(status);
        Arm64Regs cur;
        if (get_regs(pid, &cur, NULL) != 0) return -1;
        if (sig == SIGSEGV && cur.pc == 0) {
            if (out_ret) *out_ret = cur.regs[0];
            return 0;
        }
        if (sig == SIGSTOP || sig == SIGCHLD || sig == SIGURG || sig == SIGWINCH || sig == SIGALRM) {
            continue;
        }
        fprintf(stderr, "Unexpected stop sig=%d pc=0x%lx lr=0x%lx x0=0x%lx fn=0x%lx\n",
                sig, (unsigned long)cur.pc, (unsigned long)cur.regs[30],
                (unsigned long)cur.regs[0], (unsigned long)fn_addr);
        return -1;
    }
    return -1;
}

int main(int argc, char** argv) {
    if (argc < 5) {
        fprintf(stderr, "Usage: %s <pid|proc_name> <so_path> <entry_symbol> <arg>\n", argv[0]);
        return 2;
    }

    const char* target = argv[1];
    const char* so_path = argv[2];
    const char* entry_sym = argv[3];
    const char* entry_arg = argv[4];

    pid_t pid = (target[0] >= '0' && target[0] <= '9') ? (pid_t)atoi(target) : find_pid_by_name(target);
    if (pid <= 0) {
        fprintf(stderr, "Target process not found: %s\n", target);
        return 3;
    }

    uintptr_t libc_base = 0, libc_exec = 0, linker_base = 0;
    char libc_path[256] = {0}, linker_path[256] = {0};
    if (find_remote_module_info(pid, "/libc.so", &libc_base, &libc_exec, libc_path, sizeof(libc_path)) != 0 ||
        find_remote_module_info(pid, "/linker64", &linker_base, NULL, linker_path, sizeof(linker_path)) != 0) {
        fprintf(stderr, "Failed to find libc.so or linker64 in /proc/%d/maps\n", pid);
        return 4;
    }

    uintptr_t off_mmap = find_elf_symbol_offset(libc_path, "mmap");
    uintptr_t off_munmap = find_elf_symbol_offset(libc_path, "munmap");
    uintptr_t off_dlopen = find_elf_symbol_offset(linker_path, "__loader_dlopen");
    uintptr_t off_dlsym = find_elf_symbol_offset(linker_path, "__loader_dlsym");
    uintptr_t off_dlerr = find_elf_symbol_offset(linker_path, "__loader_dlerror");
    if (!off_mmap || !off_munmap || !off_dlopen || !off_dlsym) {
        fprintf(stderr, "Failed to resolve ELF offsets (mmap=%lx dlopen=%lx dlsym=%lx)\n",
                (unsigned long)off_mmap, (unsigned long)off_dlopen, (unsigned long)off_dlsym);
        return 5;
    }

    if (ptrace(PTRACE_ATTACH, pid, NULL, NULL) != 0) {
        fprintf(stderr, "PTRACE_ATTACH pid=%d failed: %s\n", pid, strerror(errno));
        return 6;
    }
    int status = 0;
    if (waitpid(pid, &status, WUNTRACED) < 0 || !WIFSTOPPED(status)) {
        fprintf(stderr, "waitpid after PTRACE_ATTACH failed\n");
        ptrace(PTRACE_DETACH, pid, NULL, NULL);
        return 7;
    }

    Arm64Regs saved_regs;
    int saved_sysno = -1;
    if (get_regs(pid, &saved_regs, &saved_sysno) != 0) {
        fprintf(stderr, "get_regs failed\n");
        ptrace(PTRACE_DETACH, pid, NULL, NULL);
        return 8;
    }

    int rc = 0;
    uint64_t remote_buf = 0;
    uint64_t mmap_args[6] = { 0, 4096, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, (uint64_t)-1, 0 };
    if (remote_call(pid, &saved_regs, libc_base + off_mmap, 6, mmap_args, &remote_buf) != 0 ||
        remote_buf == 0 || remote_buf == (uint64_t)-1) {
        fprintf(stderr, "Remote mmap failed (ret=0x%llx)\n", (unsigned long long)remote_buf);
        rc = 9;
        goto cleanup;
    }

    size_t so_len = strlen(so_path) + 1;
    size_t sym_len = strlen(entry_sym) + 1;
    size_t arg_len = strlen(entry_arg) + 1;
    uintptr_t p_so = (uintptr_t)remote_buf;
    uintptr_t p_sym = p_so + ((so_len + 15) & ~15ULL);
    uintptr_t p_arg = p_sym + ((sym_len + 15) & ~15ULL);

    if (ptrace_write(pid, p_so, so_path, so_len) != 0 ||
        ptrace_write(pid, p_sym, entry_sym, sym_len) != 0 ||
        ptrace_write(pid, p_arg, entry_arg, arg_len) != 0) {
        fprintf(stderr, "ptrace_write failed\n");
        rc = 10;
        goto cleanup_unmap;
    }

    // RTLD_NOW | RTLD_GLOBAL = 2 | 0x100 on bionic 64-bit; RTLD_NOW (2) | 0 is safe and avoids symbol pollution
    uint64_t dlopen_args[3] = { p_so, 2 /* RTLD_NOW */, (uint64_t)libc_exec };
    uint64_t handle = 0;
    if (remote_call(pid, &saved_regs, linker_base + off_dlopen, 3, dlopen_args, &handle) != 0 || handle == 0) {
        uint64_t err_ptr = 0;
        char err_buf[256] = {0};
        if (off_dlerr && remote_call(pid, &saved_regs, linker_base + off_dlerr, 0, NULL, &err_ptr) == 0 && err_ptr) {
            ptrace_read(pid, (uintptr_t)err_ptr, err_buf, sizeof(err_buf) - 1);
        }
        fprintf(stderr, "Remote dlopen('%s') failed: %s\n", so_path, err_buf[0] ? err_buf : "unknown");
        rc = 11;
        goto cleanup_unmap;
    }

    uint64_t dlsym_args[3] = { handle, p_sym, (uint64_t)libc_exec };
    uint64_t entry_addr = 0;
    if (remote_call(pid, &saved_regs, linker_base + off_dlsym, 3, dlsym_args, &entry_addr) != 0 || entry_addr == 0) {
        fprintf(stderr, "Remote dlsym('%s') failed\n", entry_sym);
        rc = 12;
        goto cleanup_unmap;
    }

    uint64_t call_args[1] = { p_arg };
    uint64_t entry_ret = 0;
    if (remote_call(pid, &saved_regs, (uintptr_t)entry_addr, 1, call_args, &entry_ret) != 0) {
        fprintf(stderr, "Remote entry call '%s' trapped\n", entry_sym);
        rc = 13;
        goto cleanup_unmap;
    }
    if ((int64_t)entry_ret < 0) {
        fprintf(stderr, "Remote entry '%s' returned error %lld\n", entry_sym, (long long)entry_ret);
        rc = 14;
    } else {
        printf("INJECT_OK pid=%d ret=%lld\n", pid, (long long)entry_ret);
    }

cleanup_unmap:
    {
        uint64_t munmap_args[2] = { remote_buf, 4096 };
        uint64_t dummy = 0;
        remote_call(pid, &saved_regs, libc_base + off_munmap, 2, munmap_args, &dummy);
    }

cleanup:
    set_regs(pid, &saved_regs, saved_sysno);
    ptrace(PTRACE_DETACH, pid, NULL, NULL);
    return rc;
}
