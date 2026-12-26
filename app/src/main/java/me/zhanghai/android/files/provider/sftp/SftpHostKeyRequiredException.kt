/* Copyright (c) 2026 Material Files contributors. All Rights Reserved. */

package me.zhanghai.android.files.provider.sftp

import android.content.Context
import me.zhanghai.android.files.fileaction.SftpHostKeyDialogActivity
import me.zhanghai.android.files.fileaction.SftpHostKeyDialogFragment
import me.zhanghai.android.files.provider.common.UserAction
import me.zhanghai.android.files.provider.common.UserActionRequiredException
import me.zhanghai.android.files.provider.sftp.client.SftpHostKeyChallenge
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.putArgs
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume

internal class SftpHostKeyRequiredException(private val challenge: SftpHostKeyChallenge) :
    UserActionRequiredException("${challenge.host}:${challenge.port}", null, "SFTP 主机密钥待确认") {
    override fun getUserAction(continuation: Continuation<Boolean>, context: Context): UserAction {
        val completed = AtomicBoolean()
        val args = SftpHostKeyDialogFragment.Args(
            challenge.host, challenge.port, challenge.pin.algorithm, challenge.pin.fingerprint,
            challenge.previousPin?.algorithm, challenge.previousPin?.fingerprint
        ) { accepted ->
            if (completed.compareAndSet(false, true)) continuation.resume(accepted)
        }
        return UserAction(
            SftpHostKeyDialogActivity::class.createIntent().putArgs(args),
            SftpHostKeyDialogFragment.getTitle(args, context),
            SftpHostKeyDialogFragment.getMessage(args, context)
        )
    }
}
