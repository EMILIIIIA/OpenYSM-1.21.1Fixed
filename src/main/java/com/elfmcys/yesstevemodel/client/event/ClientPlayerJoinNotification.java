package com.elfmcys.yesstevemodel.client.event;

import com.elfmcys.yesstevemodel.client.ClientModelManager;
import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.network.NetworkHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.util.concurrent.TimeUnit;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;

@EventBusSubscriber({Dist.CLIENT})
public class ClientPlayerJoinNotification {

    private static Connection loginConnection;
    private static long notificationDeadline;

    @SubscribeEvent
    public static void onPlayerLogin(ClientPlayerNetworkEvent.LoggingIn event) {
        Connection connection = event.getConnection();
        if (loginConnection == connection) return;

        loginConnection = connection;
        notificationDeadline = 0;
        ClientModelManager.runPendingModelCallback();
        if (!YesSteveModel.isAvailable()) {
            YesSteveModel.sendUnavailableMessage();
        } else if (!Minecraft.getInstance().isLocalServer()) {
            notificationDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (notificationDeadline == 0 || System.nanoTime() - notificationDeadline < 0) return;

        notificationDeadline = 0;
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null && player.connection.getConnection() == loginConnection
                && player.connection.isAcceptingMessages() && !NetworkHandler.isConnectionValid(loginConnection)) {
            player.sendSystemMessage(Component.translatable("message.yes_steve_model.client.server_not_found"));
        }
    }

    @SubscribeEvent
    public static void onPlayerLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        if (event.getConnection() != loginConnection) return;
        loginConnection = null;
        notificationDeadline = 0;
        if (YesSteveModel.isAvailable()) {
            ClientModelManager.resetSync();
        }
    }
}
