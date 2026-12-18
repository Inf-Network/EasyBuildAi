package cn.infnetwork.easybuildai.session

import cn.infnetwork.easybuildai.construction.BuildDatabase
import java.util.UUID

/** Player preferences use a reserved session UUID so construction deletion preserves consent. */
internal class AiExpansionConsent(private val db: BuildDatabase) {
    data class State(val enabled: Boolean = false, val revision: Long = 0)

    fun state(player: UUID): State = db.get("ai-expansion", player, State::class.java) ?: State()

    fun toggle(player: UUID): State = db.transaction {
        val previous = state(player)
        State(!previous.enabled, Math.incrementExact(previous.revision)).also {
            db.put("ai-expansion", player, UUID(0, 0), it)
        }
    }

    fun authorize(player: UUID): State = state(player).also {
        require(it.enabled) { "尚未允许 AI 扩区，请在游戏内执行 /ebai ai-expand 开启。" }
    }

    fun verify(player: UUID, approved: State) {
        require(approved.enabled && state(player) == approved) { "AI 扩区授权已变化，请重新检查 /ebai ai-expand status。" }
    }
}
