package dev.phoneagent.app

import android.app.Application

class PhoneAgentApplication : Application() {
    lateinit var container: PhoneAgentContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = PhoneAgentContainer(this)
    }
}
