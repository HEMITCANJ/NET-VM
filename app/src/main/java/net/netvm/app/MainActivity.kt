package net.netvm.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import net.netvm.app.ui.detail.VmDetailScreen
import net.netvm.app.ui.importing.ImportScreen
import net.netvm.app.ui.market.MarketScreen
import net.netvm.app.ui.screens.HomeScreen
import net.netvm.app.ui.settings.SettingsScreen
import net.netvm.app.ui.theme.NetVmPalette
import net.netvm.app.ui.theme.NetVmTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            NetVmTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = NetVmPalette.Background) {
                    NetVmRoot()
                }
            }
        }
    }
}

object Routes {
    const val HOME = "home"
    const val VM_DETAIL = "vm/{vmId}"
    const val IMPORT = "import"
    const val MARKET = "market"
    const val SETTINGS = "settings"

    fun vmDetail(vmId: String) = "vm/$vmId"
}

@Composable
fun NetVmRoot() {
    val navController = rememberNavController()
    NavHost(navController = navController, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(
                onOpenVm = { id -> navController.navigate(Routes.vmDetail(id)) },
                onOpenMarket = { navController.navigate(Routes.MARKET) },
                onOpenImport = { navController.navigate(Routes.IMPORT) },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) },
            )
        }
        composable(Routes.IMPORT) {
            ImportScreen(
                onBack = { navController.popBackStack() },
                onImported = { id ->
                    navController.popBackStack()
                    navController.navigate(Routes.vmDetail(id))
                },
            )
        }
        composable(
            route = Routes.VM_DETAIL,
            arguments = listOf(navArgument("vmId") { type = NavType.StringType }),
        ) { entry ->
            val vmId = entry.arguments?.getString("vmId") ?: return@composable
            VmDetailScreen(
                vmId = vmId,
                onBack = { navController.popBackStack() },
            )
        }
        composable(Routes.MARKET) {
            MarketScreen(onBack = { navController.popBackStack() })
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(onBack = { navController.popBackStack() })
        }
    }
}
