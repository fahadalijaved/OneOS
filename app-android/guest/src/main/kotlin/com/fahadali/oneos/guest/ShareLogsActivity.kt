package com.fahadali.oneos.guest

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/**
 * Share logs (docs/guest-live-spec.md section 2.2), dialogs only over whatever was on screen: asks which logs
 * (unless the card already said), sends the request, follows the agent's status, then shares the zip
 * ([ShareLogs]). Opened by the card, the "Share logs" shortcut and the tile.
 *
 * Not kept in Recents and gone once left (manifest): only a tap in this moment sends a request, never a screen
 * restored later (the lesson of ReturnSplashActivity). "Hide" leaves the job running; opening Share logs again
 * follows it and shares the zip when it is there.
 */
class ShareLogsActivity : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var dialog: AlertDialog? = null
    private var progressText: TextView? = null
    private var progressBar: ProgressBar? = null
    private var preparing = false
    private var following = false

    private val poll = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            render(ShareLogs.job(this@ShareLogsActivity))
            if (following && !preparing) handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!GuestAgent.logsOffered()) {
            message(getString(R.string.share_logs_unavailable))
            return
        }
        intent.getStringExtra(EXTRA_ERROR)?.let {
            message(it)
            return
        }
        val job = ShareLogs.job(this)
        val mode = GuestAgent.Mode.byWord(intent.getStringExtra(EXTRA_MODE))?.takeIf { savedInstanceState == null && fresh() }
        val ready = ShareLogs.unshared(this)
        when {
            job.running || intent.getBooleanExtra(EXTRA_FOLLOW, false) || savedInstanceState?.getBoolean(STATE_FOLLOWING) == true -> follow()
            // The card's choice, unless the same kind of zip is already waiting to be sent.
            mode != null && ready != null && ready.mode == mode -> follow()
            mode != null -> start(mode)
            else -> choose(ready)
        }
    }

    /** Only a tap of the last minute starts a job (not an intent replayed from history). */
    private fun fresh(): Boolean {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return false
        val age = System.currentTimeMillis() - intent.getLongExtra(EXTRA_ASKED_AT, 0L)
        return age in 0..ASK_VALID_MS
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_FOLLOWING, following)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        dialog?.let {
            it.setOnDismissListener(null)
            it.dismiss()
        }
        dialog = null
        super.onDestroy()
    }

    /** Shows [d]; closing it (any button, back) closes this screen. */
    private fun show(d: AlertDialog) {
        dialog?.let {
            it.setOnDismissListener(null)
            it.dismiss()
        }
        d.setOnDismissListener { if (dialog === d) finish() }
        dialog = d
        d.show()
    }

    private fun message(text: String) {
        following = false
        handler.removeCallbacks(poll)
        show(AlertDialog.Builder(this).setTitle(R.string.share_logs_title).setMessage(text)
            .setPositiveButton(android.R.string.ok, null).create())
    }

    private fun choose(ready: ShareLogs.Job.Ready?) {
        val modes = listOf(GuestAgent.Mode.SHORT, GuestAgent.Mode.FULL, GuestAgent.Mode.PREV)
        val labels = mutableListOf<CharSequence>()
        if (ready != null) labels += getString(R.string.share_logs_send_ready, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ready.at)))
        labels += listOf(getString(R.string.share_logs_short), getString(R.string.share_logs_full), getString(R.string.share_logs_prev))
        show(AlertDialog.Builder(this).setTitle(R.string.share_logs_title)
            .setItems(labels.toTypedArray()) { _, which ->
                val i = if (ready != null) which - 1 else which
                if (i < 0) follow() else start(modes[i])
            }
            .setNegativeButton(android.R.string.cancel, null).create())
    }

    private fun start(mode: GuestAgent.Mode) {
        try {
            ShareLogs.start(this, mode)
        } catch (_: ShareLogs.NotReady) {
            message(getString(R.string.share_logs_not_ready))
            return
        } catch (e: IOException) {
            message(getString(R.string.share_logs_request_failed, e.message ?: e.javaClass.simpleName))
            return
        }
        follow()
    }

    /** The progress dialog, updated every second from the agent's status. */
    private fun follow() {
        following = true
        val pad = (24 * resources.displayMetrics.density).toInt()
        val text = TextView(this).apply { setTextAppearance(android.R.style.TextAppearance_Material_Body1) }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        val note = TextView(this).apply {
            setTextAppearance(android.R.style.TextAppearance_Material_Caption)
            setText(R.string.share_logs_note)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(text)
            addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad / 2; bottomMargin = pad / 2 })
            addView(note)
        }
        progressText = text
        progressBar = bar
        val d = AlertDialog.Builder(this).setTitle(R.string.share_logs_title).setView(box)
            // The job goes on; opening Share logs again picks it up.
            .setNegativeButton(R.string.share_logs_hide, null).create()
        d.setCanceledOnTouchOutside(false)
        show(d)
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    private fun progress(text: String, done: Int = -1, total: Int = 0) {
        progressText?.text = text
        progressBar?.apply {
            if (total > 0 && done >= 0) {
                isIndeterminate = false
                max = total
                this.progress = done
            } else {
                isIndeterminate = true
            }
        }
    }

    private fun render(job: ShareLogs.Job) {
        when (job) {
            is ShareLogs.Job.Waiting -> progress(getString(if (job.slow) R.string.share_logs_slow else R.string.share_logs_waiting))
            is ShareLogs.Job.Collecting -> progress(getString(R.string.share_logs_collecting, job.done, job.total), job.done, job.total)
            is ShareLogs.Job.Ready -> prepare(job)
            is ShareLogs.Job.Failed -> message(getString(R.string.share_logs_failed, job.why))
            ShareLogs.Job.NoAnswer -> {
                ShareLogs.abandon(this)
                message(getString(R.string.share_logs_no_answer))
            }
            // Sent already, or nothing asked: nothing to follow.
            ShareLogs.Job.Shared, ShareLogs.Job.None -> {
                following = false
                finish()
            }
        }
    }

    /** Copies the zip off the main thread, then shares it. */
    private fun prepare(job: ShareLogs.Job.Ready) {
        if (preparing) return
        preparing = true
        progress(getString(R.string.share_logs_copying, Formatter.formatShortFileSize(this, job.bytes.coerceAtLeast(0))))
        val app = applicationContext
        Thread {
            val result = runCatching { ShareLogs.prepare(app, job.name, job.bytes) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                preparing = false
                following = false
                result.fold({ share(it) }, { message(getString(R.string.share_logs_failed, it.message ?: it.javaClass.simpleName)) })
            }
        }.start()
    }

    private fun caption(): String = GuestName.read()?.let { getString(R.string.share_logs_caption_in, it) } ?: getString(R.string.share_logs_caption)

    private fun share(file: File) {
        if (ShareLogs.toTelegram(this, file, caption())) {
            ShareLogs.markShared(this, file.name)
            finish()
            return
        }
        // No Telegram here: bring it from One UI (it arrives signed in), share another way, or send after the return.
        show(AlertDialog.Builder(this).setTitle(R.string.share_logs_no_telegram_title)
            .setMessage(R.string.share_logs_no_telegram)
            .setPositiveButton(R.string.share_logs_bring) { _, _ ->
                // The zip stays in the cache: Share logs offers it again once Telegram is here.
                startActivity(Intent(this, BringAppsActivity::class.java))
            }
            .setNeutralButton(R.string.share_logs_other_app) { _, _ ->
                if (ShareLogs.toAnyApp(this, file, caption(), getString(R.string.share_logs_title))) ShareLogs.markShared(this, file.name)
                else Toast.makeText(applicationContext, R.string.share_logs_no_app, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(R.string.share_logs_later) { _, _ ->
                // This screen closes with the dialog: the note outlives it.
                Toast.makeText(applicationContext, R.string.share_logs_later_toast, Toast.LENGTH_LONG).show()
            }
            .create())
    }

    companion object {
        /** `short`, `full` or `prev` ([GuestAgent.Mode.word]): the card's choice. */
        const val EXTRA_MODE = "com.fahadali.oneos.guest.LOGS_MODE"
        /** The tile already sent the request: only follow it. */
        const val EXTRA_FOLLOW = "com.fahadali.oneos.guest.LOGS_FOLLOW"
        /** The tile could not send the request: say why. */
        const val EXTRA_ERROR = "com.fahadali.oneos.guest.LOGS_ERROR"
        const val EXTRA_ASKED_AT = "asked_at"
        private const val STATE_FOLLOWING = "following"
        private const val ASK_VALID_MS = 60_000L

        fun intent(ctx: Context, mode: GuestAgent.Mode?): Intent = Intent(ctx, ShareLogsActivity::class.java).also { i ->
            mode?.let { i.putExtra(EXTRA_MODE, it.word).putExtra(EXTRA_ASKED_AT, System.currentTimeMillis()) }
        }
    }
}
