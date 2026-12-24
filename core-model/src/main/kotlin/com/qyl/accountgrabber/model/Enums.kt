package com.qyl.accountgrabber.model

import kotlinx.serialization.Serializable

@Serializable
enum class GroupStatus { ACTIVE, PAUSED, COMPLETED }

@Serializable
enum class AccountStatus { SUCCESS, FAILED }

@Serializable
enum class RunMode { SERIAL, PARALLEL }

/** 全局调度状态（计划书 4.1） */
@Serializable
enum class SchedulerState { IDLE, RUNNING, PAUSED, STAGNATED, STOPPED }

/** 单任务状态（计划书 4.2） */
@Serializable
enum class TaskState {
    IDLE, WAITING, PREPARE, AWAIT_DISTRIBUTION, LOGIN, OPEN_SETTINGS,
    CHANGE_PASSWORD, LOGOUT, SAVE_SUCCESS, FAILED, STOPPED
}

@Serializable
enum class FailureType {
    NO_DISTRIBUTION, EXTRACT_FAILED, POPUP_EXTRACT_FAILED, POPUP_CLOSE_FAILED, AUTO_LOGIN_NOT_DETECTED,
    LOGIN_FAILED, CHANGE_PASSWORD_FAILED, LOGOUT_FAILED,
    WORKER_CRASH, WORKER_TIMEOUT, NETWORK_ERROR, UNKNOWN
}

@Serializable
enum class LogLevel { DEBUG, INFO, WARN, ERROR }

@Serializable
enum class OcrMode { AUTO, DOM, OCR }

@Serializable
enum class IsolationBackend { AUTO, PROFILE, SERIAL }

@Serializable
enum class ExportFormat { CSV, TXT, JSON }