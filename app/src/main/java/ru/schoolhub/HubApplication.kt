package ru.schoolhub

import android.app.Application
import ru.schoolhub.data.HubDatabase
import ru.schoolhub.data.NicknameStore
import ru.schoolhub.room.RoomCoordinator

class HubApplication : Application() {
    val graph: AppGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AppGraph(this)
    }

    override fun onTerminate() {
        graph.rooms.close()
        super.onTerminate()
    }
}

class AppGraph(context: Application) {
    val database = HubDatabase.get(context)
    val nicknameStore = NicknameStore(context)
    val rooms = RoomCoordinator(context, database.chatDao(), nicknameStore)
}
