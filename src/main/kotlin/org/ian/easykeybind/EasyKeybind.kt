package org.ian.easykeybind

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.neoforged.fml.common.Mod
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent
import net.neoforged.fml.loading.FMLPaths
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent
import net.neoforged.neoforge.client.event.RegisterShadersEvent
import net.neoforged.neoforge.client.settings.KeyConflictContext
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger
import org.ian.easykeybind.client.ui.ModernUiShaders
import org.ian.easykeybind.core.config.KeybindConfigStore
import org.ian.easykeybind.platform.ClientEventBridge
import org.ian.easykeybind.platform.ClientPlatformAdapter
import org.ian.easykeybind.platform.KeyConflictResolver
import thedarkcolour.kotlinforforge.neoforge.forge.MOD_BUS
import thedarkcolour.kotlinforforge.neoforge.forge.runForDist

@Mod(EasyKeybind.ID)
object EasyKeybind {
    const val ID = "easykeybind"
    const val KEY_CATEGORY = "key.categories.easykeybind"

    val LOGGER: Logger = LogManager.getLogger(ID)

    val OPEN_MANAGER_KEY: KeyMapping by lazy {
        KeyMapping(
            KeybindConfigStore.MOD_OPEN_MANAGER_KEY_ID,
            KeyConflictContext.UNIVERSAL,
            InputConstants.Type.SCANCODE,
            115,
            KEY_CATEGORY
        )
    }

    init {
        runForDist(
            clientTarget = {
                MOD_BUS.addListener(::onRegisterKeyMappings)
                MOD_BUS.addListener(::onClientSetup)
                MOD_BUS.addListener(ModernUiShaders::onRegisterShaders)
                ClientPlatformAdapter.registerModConfigScreen()
            },
            serverTarget = {
                LOGGER.log(Level.INFO, "EasyKeybind is a client-side mod and remains inactive on dedicated servers.")
            }
        )
    }

    private fun onRegisterKeyMappings(event: RegisterKeyMappingsEvent) {
        event.register(OPEN_MANAGER_KEY)
    }

    private fun onClientSetup(event: FMLClientSetupEvent) {
        event.enqueueWork {
            KeyConflictResolver.init(FMLPaths.CONFIGDIR.get())
            ClientEventBridge.register()
            LOGGER.log(Level.INFO, "EasyKeybind client keybind conflict resolver initialized.")
        }
    }
}
