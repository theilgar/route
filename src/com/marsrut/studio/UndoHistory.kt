package com.marsrut.studio

/** Undo snapshots per route id, newest last; each route keeps at most [LIMIT]. */
class UndoHistory {
    private val stacks = mutableMapOf<String, MutableList<RouteModel>>()

    /** Remembers a copy of [route] as it is now, before an edit. */
    fun push(route: RouteModel) {
        val list = stacks.getOrPut(route.id) { mutableListOf() }
        list.add(RouteOps.cloneRoute(route))
        if (list.size > LIMIT) list.removeAt(0)
    }

    /** Takes the newest snapshot of [routeId] out of the history; null when there is none. */
    fun pop(routeId: String): RouteModel? {
        val list = stacks[routeId]
        if (list.isNullOrEmpty()) return null
        return list.removeAt(list.lastIndex)
    }

    fun count(routeId: String): Int = stacks[routeId]?.size ?: 0

    /** Snapshot count per route id, for the "Geri (n)" badges. */
    fun counts(): Map<String, Int> = stacks.mapValues { it.value.size }

    fun clear() = stacks.clear()

    /** Removes the histories of deleted routes [ids]; [restore] puts them back if the delete is undone. */
    fun detach(ids: Collection<String>): Map<String, MutableList<RouteModel>> {
        return ids.mapNotNull { id -> stacks.remove(id)?.let { id to it } }.toMap()
    }

    fun restore(saved: Map<String, MutableList<RouteModel>>) {
        stacks.putAll(saved)
    }

    private companion object {
        const val LIMIT = 30
    }
}
