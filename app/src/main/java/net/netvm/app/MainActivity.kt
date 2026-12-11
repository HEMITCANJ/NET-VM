package net.netvm.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import net.netvm.app.ui.screens.HomeScreen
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
    }
}
