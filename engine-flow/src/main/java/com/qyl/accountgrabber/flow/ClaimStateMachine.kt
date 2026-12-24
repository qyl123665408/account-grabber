package com.qyl.accountgrabber.flow

import com.qyl.accountgrabber.model.TaskState

/**
 * 单任务状态机（计划书 4.2）：定义合法迁移，非法迁移直接抛错（便于单测发现流程错误）。
 */
class ClaimStateMachine(initial: TaskState = TaskState.IDLE) {

    var state: TaskState = initial
        private set

    fun canTransitionTo(next: TaskState): Boolean = next in allowed[state].orEmpty()

    fun transitionTo(next: TaskState) {
        require(canTransitionTo(next)) { "非法状态迁移：$state → $next" }
        state = next
    }

    companion object {
        private val allowed: Map<TaskState, Set<TaskState>> = mapOf(
            TaskState.IDLE to setOf(TaskState.WAITING, TaskState.PREPARE, TaskState.STOPPED),
            TaskState.WAITING to setOf(TaskState.PREPARE, TaskState.IDLE, TaskState.STOPPED),
            TaskState.PREPARE to setOf(TaskState.AWAIT_DISTRIBUTION, TaskState.FAILED, TaskState.STOPPED, TaskState.WAITING),
            TaskState.AWAIT_DISTRIBUTION to setOf(TaskState.LOGIN, TaskState.OPEN_SETTINGS, TaskState.FAILED, TaskState.STOPPED, TaskState.AWAIT_DISTRIBUTION, TaskState.PREPARE),
            TaskState.LOGIN to setOf(TaskState.OPEN_SETTINGS, TaskState.FAILED, TaskState.STOPPED, TaskState.LOGIN),
            TaskState.OPEN_SETTINGS to setOf(TaskState.CHANGE_PASSWORD, TaskState.FAILED, TaskState.STOPPED, TaskState.OPEN_SETTINGS),
            // V1.012：改密成功即可先进入 SAVE_SUCCESS（立即落库），随后再尝试退出登录并在结束时回到 SAVE_SUCCESS
            TaskState.CHANGE_PASSWORD to setOf(TaskState.LOGOUT, TaskState.SAVE_SUCCESS, TaskState.FAILED, TaskState.STOPPED, TaskState.CHANGE_PASSWORD),
            TaskState.LOGOUT to setOf(TaskState.SAVE_SUCCESS, TaskState.FAILED, TaskState.STOPPED, TaskState.LOGOUT),
            TaskState.SAVE_SUCCESS to setOf(TaskState.LOGOUT, TaskState.WAITING, TaskState.IDLE, TaskState.STOPPED),
            TaskState.FAILED to setOf(TaskState.WAITING, TaskState.IDLE, TaskState.STOPPED),
            TaskState.STOPPED to setOf(TaskState.WAITING, TaskState.PREPARE, TaskState.IDLE),
        )
    }
}