package com.jarvis.app
import android.os.CountDownTimer
class CountdownTimer {
    fun start(seconds: Long, onTick: (Long) -> Unit, onFinish: () -> Unit): CountDownTimer {
        return object : CountDownTimer(seconds * 1000, 1000) {
            override fun onTick(millisUntilFinished: Long) { onTick(millisUntilFinished / 1000) }
            override fun onFinish() { onFinish() }
        }.start()
    }
}
