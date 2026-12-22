package io.github.slopcommunistcooperative.meowmos.data.platform

import io.github.slopcommunistcooperative.meowmos.data.constant.KubusException
import platform.Foundation.NSLog

/** Only fixed event names and application error codes may reach the device log. */
class IosKubusLogger : KubusLogger {
    override fun d(tag: String, message: String) = Unit

    override fun w(tag: String, message: String, throwable: Throwable?) = record("warning", tag, throwable)

    override fun e(tag: String, message: String, throwable: Throwable?) = record("error", tag, throwable)

    private fun record(level: String, tag: String, throwable: Throwable?) {
        val event = if (tag == "MemoSpaceCache") "space-cache" else "shared"
        val code = (throwable as? KubusException)?.code?.name ?: "unknown"
        NSLog("Kubus $event $level ($code)")
    }
}
