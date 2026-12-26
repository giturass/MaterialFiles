/* Copyright (c) 2026 Material Files contributors. All Rights Reserved. */

package me.zhanghai.android.files.fileaction

import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.os.Bundle
import android.os.Parcel
import androidx.appcompat.app.AppCompatDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.parcelize.Parceler
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.sftp.client.SftpHostKeyChallenge
import me.zhanghai.android.files.provider.sftp.client.SftpHostKeyPin
import me.zhanghai.android.files.provider.sftp.client.SftpHostKeys
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.RemoteCallback
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.finish
import me.zhanghai.android.files.util.getArgs
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.readParcelable
import me.zhanghai.android.files.util.showToast

class SftpHostKeyDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()
    private var isListenerNotified = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isListenerNotified = savedInstanceState?.getBoolean(STATE_NOTIFIED) ?: false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_NOTIFIED, isListenerNotified)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        MaterialAlertDialogBuilder(requireContext(), theme)
            .setTitle(getTitle(args, requireContext()))
            .setMessage(getMessage(args, requireContext()))
            .setPositiveButton(R.string.sftp_host_key_trust) { _, _ -> onTrust() }
            .setNegativeButton(R.string.sftp_host_key_reject) { _, _ ->
                notifyListenerOnce(false)
                finish()
            }
            .create().apply { setCanceledOnTouchOutside(false) }

    private fun onTrust() {
        val previous = args.previousFingerprint?.let {
            SftpHostKeyPin(checkNotNull(args.previousAlgorithm), it)
        }
        val challenge = SftpHostKeyChallenge(
            args.host, args.port, SftpHostKeyPin(args.algorithm, args.fingerprint), previous
        )
        val accepted = try {
            SftpHostKeys.trust.accept(challenge).also {
                if (!it) showToast(R.string.sftp_host_key_save_failed)
            }
        } catch (exception: Exception) {
            showToast(R.string.sftp_host_key_save_failed)
            false
        }
        notifyListenerOnce(accepted)
        finish()
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        notifyListenerOnce(false)
        finish()
    }

    fun onFinish() = notifyListenerOnce(false)

    private fun notifyListenerOnce(accepted: Boolean) {
        if (isListenerNotified) return
        isListenerNotified = true
        args.listener(accepted)
    }

    companion object {
        private const val STATE_NOTIFIED = "notified"

        fun getTitle(args: Args, context: Context): String = context.getString(
            if (args.previousFingerprint == null) R.string.sftp_host_key_title
            else R.string.sftp_host_key_changed_title
        )

        fun getMessage(args: Args, context: Context): String {
            val host = if (':' in args.host) "[${args.host}]" else args.host
            val identity = "$host:${args.port}\n${args.fingerprint}"
            return if (args.previousFingerprint == null) identity
            else context.getString(R.string.sftp_host_key_changed_warning) + "\n\n" + identity
        }
    }

    @Parcelize
    class Args(
        val host: String,
        val port: Int,
        val algorithm: String,
        val fingerprint: String,
        val previousAlgorithm: String?,
        val previousFingerprint: String?,
        val listener: @WriteWith<ListenerParceler>() (Boolean) -> Unit
    ) : ParcelableArgs {
        object ListenerParceler : Parceler<(Boolean) -> Unit> {
            override fun create(parcel: Parcel): (Boolean) -> Unit =
                parcel.readParcelable<RemoteCallback>()!!.let { callback ->
                    { accepted -> callback.sendResult(Bundle().putArgs(ListenerArgs(accepted))) }
                }

            override fun ((Boolean) -> Unit).write(parcel: Parcel, flags: Int) {
                parcel.writeParcelable(RemoteCallback {
                    this(it.getArgs<ListenerArgs>().accepted)
                }, flags)
            }

            @Parcelize
            private class ListenerArgs(val accepted: Boolean) : ParcelableArgs
        }
    }
}
