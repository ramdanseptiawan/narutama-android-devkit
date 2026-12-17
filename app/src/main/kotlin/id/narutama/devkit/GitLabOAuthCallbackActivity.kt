package id.narutama.devkit

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import id.narutama.devkit.core.security.GITLAB_OAUTH_REDIRECT_URI

internal const val ACTION_GITLAB_OAUTH_CALLBACK = "id.narutama.devkit.action.GITLAB_OAUTH_CALLBACK"

class GitLabOAuthCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callback = intent.data
        if (intent.action == Intent.ACTION_VIEW &&
            callback?.toString()?.substringBefore('?') == GITLAB_OAUTH_REDIRECT_URI
        ) {
            startActivity(Intent(this, MainActivity::class.java).apply {
                action = ACTION_GITLAB_OAUTH_CALLBACK
                data = callback
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            })
        }
        finish()
    }
}
