package com.animefire.km

import android.app.Application
import com.animefire.km.data.Repo
import com.animefire.km.data.UserStore
import com.animefire.km.domain.CatalogUseCases
import com.animefire.km.work.NotifyWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class AppContainer(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val repo = Repo(app)
    val store = UserStore(app, scope)
    val useCases = CatalogUseCases(repo)
}

class AnimeFireApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        NotifyWorker.createChannel(this)
        NotifyWorker.schedule(this)
        NotifyWorker.checkNow(this)
    }
}
