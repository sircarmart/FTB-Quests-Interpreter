package com.curimz.ftbqinterpreter.forge;

import com.curimz.ftbqinterpreter.forge.client.ClientInterpreter;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.network.NetworkConstants;
import org.slf4j.Logger;

@Mod(FtbqInterpreter.MOD_ID)
public final class FtbqInterpreter {

    public static final String MOD_ID = "ftbquests_interpreter";
    public static final Logger LOGGER = LogUtils.getLogger();

    public FtbqInterpreter() {
        // Client-only mod: never require it on the other side of a connection.
        ModLoadingContext.get().registerExtensionPoint(IExtensionPoint.DisplayTest.class,
                () -> new IExtensionPoint.DisplayTest(() -> NetworkConstants.IGNORESERVERONLY, (remote, isServer) -> true));

        if (FMLEnvironment.dist == Dist.CLIENT) {
            ClientInterpreter.init();
        } else {
            LOGGER.info("FTB Quests Interpreter is client-only; it does nothing on a dedicated server.");
        }
    }
}
