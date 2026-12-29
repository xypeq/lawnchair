package app.lawnchair.search

import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.allapps.ActivityAllAppsContainerView
import com.android.launcher3.allapps.search.AllAppsSearchUiDelegate
import com.android.launcher3.allapps.search.SearchAdapterProvider
import com.android.launcher3.views.ActivityContext

class LawnchairSearchUiDelegate(private val appsView: ActivityAllAppsContainerView<*>) : AllAppsSearchUiDelegate(appsView) {

    // Read once: changing it recreates the launcher
    private val searchBarAtBottom = PreferenceManager2.getInstance(appsView.context).run {
        drawerSearchBarAtBottom.firstCached() && !hideAppDrawerSearchBar.firstCached()
    }

    override fun isSearchBarAtBottom() = searchBarAtBottom

    override fun createMainAdapterProvider(): SearchAdapterProvider<*> {
        return LawnchairSearchAdapterProvider(ActivityContext.lookupContext(appsView.context), appsView)
    }
}
