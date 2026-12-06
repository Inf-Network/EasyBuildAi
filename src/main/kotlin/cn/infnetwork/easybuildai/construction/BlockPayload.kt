package cn.infnetwork.easybuildai.construction

/** Existing plain state strings remain valid in persisted plans and history. */
internal object BlockPayload {
    const val MAX_PLAN_NBT_BYTES = 16384
    const val MAX_SNAPSHOT_NBT_BYTES = 65536

    fun state(payload: String): String = payload.substringBefore('\n')
    fun nbt(payload: String): String? = payload.substringAfter('\n', "").ifEmpty { null }
    fun withNbt(state: String, nbt: String): String = "$state\n$nbt"

    fun protected(state: String): Boolean = state.substringBefore('[') in protectedStates

    private val protectedStates = setOf(
        "minecraft:command_block", "minecraft:chain_command_block", "minecraft:repeating_command_block",
        "minecraft:structure_block", "minecraft:jigsaw", "minecraft:structure_void",
    )
}
