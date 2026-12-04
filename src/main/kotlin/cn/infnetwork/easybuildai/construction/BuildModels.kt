package cn.infnetwork.easybuildai.construction

import java.util.UUID

internal data class Voxel(val x: Int, val y: Int, val z: Int, val state: String) {
    fun key(): String = "$x,$y,$z"
}
internal data class Change(val block: Voxel, val before: String, val after: String)
internal data class Plan(val id: UUID, val session: UUID, val blocks: List<Voxel>, val chunks: Int)
internal data class BuildTask(
    val id: UUID, val session: UUID, val actor: UUID, val plan: UUID?, val kind: String,
    val blocks: List<Voxel>, val expected: Map<String, String> = emptyMap(),
    val state: String = "QUEUED", val cursor: Int = 0, val conflicts: Int = 0,
    val journal: List<Change> = emptyList(), val pending: List<Change> = emptyList(), val source: UUID? = null, val error: String = "", val stopRequested: Boolean = false,
    val created: Long = System.currentTimeMillis(),
) {
    fun busy(): Boolean = state in setOf("QUEUED", "VALIDATING", "RUNNING")
}
internal data class Checkpoint(
    val id: UUID, val session: UUID, val parent: UUID?, val author: UUID, val time: Long,
    val message: String, val states: Map<String, String>,
)
internal data class Receipt(val session: UUID, val digest: String, val result: String)

internal data class ManagedBaseline(val states: Map<String, String>)
