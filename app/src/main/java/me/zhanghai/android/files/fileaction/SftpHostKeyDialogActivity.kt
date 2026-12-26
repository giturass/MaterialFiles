/* Copyright (c) 2026 Material Files contributors. All Rights Reserved. */

package me.zhanghai.android.files.fileaction

import android.os.Bundle
import android.view.View
import androidx.fragment.app.commit
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.putArgs

class SftpHostKeyDialogActivity : AppActivity() {
    private val args by args<SftpHostKeyDialogFragment.Args>()
    private lateinit var fragment: SftpHostKeyDialogFragment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        findViewById<View>(android.R.id.content)
        val tag = SftpHostKeyDialogFragment::class.java.name
        if (savedInstanceState == null) {
            fragment = SftpHostKeyDialogFragment().putArgs(args)
            supportFragmentManager.commit { add(fragment, tag) }
        } else {
            fragment = supportFragmentManager.findFragmentByTag(tag) as SftpHostKeyDialogFragment
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) fragment.onFinish()
    }
}
