/* Copyright (c) 2026 Material Files contributors. All Rights Reserved. */

package me.zhanghai.android.files.provider.sftp.client

import android.content.Context
import me.zhanghai.android.files.app.application
import java.io.IOException

internal object SftpHostKeys {
    private val preferences
        get() = application.getSharedPreferences("sftp_host_keys", Context.MODE_PRIVATE)

    val trust = SftpHostKeyTrust(
        { host, port ->
            preferences.getString("$port:$host", null)?.let { encoded ->
                val parts = encoded.split('\n', limit = 2)
                if (parts.size != 2 || parts[0].isEmpty()
                    || !Regex("^SHA256:[A-Za-z0-9+/]{43}$").matches(parts[1])) {
                    throw IOException("已保存的 SFTP 主机密钥无效。")
                }
                SftpHostKeyPin(parts[0], parts[1])
            }
        },
        { host, port, pin ->
            val store = preferences
            val key = "$port:$host"
            val previous = store.getString(key, null)
            val saved = store.edit().putString(key, "${pin.algorithm}\n${pin.fingerprint}").commit()
            if (!saved) {
                // SharedPreferences updates memory even when commit() cannot persist to disk.
                store.edit().apply {
                    if (previous == null) remove(key) else putString(key, previous)
                }.commit()
            }
            saved
        }
    )
}
