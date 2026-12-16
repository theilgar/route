    .text
    .extern marsrut_jni_dispatch

.Lcommon_bridge:
    mov x17, sp
    sub sp, sp, #224
    stp x29, x30, [sp, #0xa0]
    add x29, sp, #0xa0

    str x16, [sp, #0x00]
    str x17, [sp, #0x08]
    stp x0, x1, [sp, #0x10]
    stp x2, x3, [sp, #0x20]
    stp x4, x5, [sp, #0x30]
    stp x6, x7, [sp, #0x40]
    stp d0, d1, [sp, #0x50]
    stp d2, d3, [sp, #0x60]
    stp d4, d5, [sp, #0x70]
    stp d6, d7, [sp, #0x80]
    stp xzr, xzr, [sp, #0x90]

    mov x0, sp
    bl marsrut_jni_dispatch

    ldr x0, [sp, #0x90]
    ldr d0, [sp, #0x98]

    ldp x29, x30, [sp, #0xa0]
    add sp, sp, #224
    ret

.macro DEFINE_STUB idx
    .type marsrut_hook_stub_\idx, %function
    .hidden marsrut_hook_stub_\idx
    .global marsrut_hook_stub_\idx
    .balign 16
marsrut_hook_stub_\idx:
    hint #38
    mov x16, #\idx
    b .Lcommon_bridge
.endm

    .irp idx, 0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31,32,33,34,35,36,37,38,39,40,41,42,43,44,45,46,47,48,49,50,51,52,53,54,55,56,57,58,59,60,61,62,63,64,65,66,67,68,69,70,71,72,73,74,75,76,77,78,79,80,81,82,83,84,85,86,87,88,89,90,91,92,93,94,95,96,97,98,99,100,101,102,103,104,105,106,107,108,109,110,111,112,113,114,115,116,117,118,119,120,121,122,123,124,125,126,127
    DEFINE_STUB \idx
    .endr

    .section .data.rel.ro,"aw",@progbits
    .global marsrut_hook_stubs
    .balign 8
marsrut_hook_stubs:
    .irp idx, 0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31,32,33,34,35,36,37,38,39,40,41,42,43,44,45,46,47,48,49,50,51,52,53,54,55,56,57,58,59,60,61,62,63,64,65,66,67,68,69,70,71,72,73,74,75,76,77,78,79,80,81,82,83,84,85,86,87,88,89,90,91,92,93,94,95,96,97,98,99,100,101,102,103,104,105,106,107,108,109,110,111,112,113,114,115,116,117,118,119,120,121,122,123,124,125,126,127
    .quad marsrut_hook_stub_\idx
    .endr
