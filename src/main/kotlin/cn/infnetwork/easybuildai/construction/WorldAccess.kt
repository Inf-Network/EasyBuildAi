package cn.infnetwork.easybuildai.construction

import cn.infnetwork.easybuildai.session.BuildSession

internal data class ObservedBlock(val state: String, val blockEntity: Boolean)
internal interface WorldAccess {
    fun canonical(state: String): String
    fun validate(session: BuildSession)
    fun read(session: BuildSession, block: Voxel): ObservedBlock
    fun write(session: BuildSession, block: Voxel, state: String)
    fun release()
}
