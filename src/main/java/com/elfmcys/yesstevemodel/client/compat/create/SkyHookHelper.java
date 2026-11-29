package com.elfmcys.yesstevemodel.client.compat.create;

import com.simibubi.create.foundation.render.PlayerSkyhookRenderer;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.Set;

/*
 * 原来是通过 PlayerSkyhookRendererAccessor 这个 @Accessor mixin 拿 Create 的私有静态字段，
 * 但那个 mixin 把 @Accessor 写在了带方法体的 static 接口方法上（Mixin 对 static accessor
 * 的处理很脆，加载失败就是启动崩溃）。Create 装着的时候这个 mixin 一定会被加进配置，
 * 所以这里改成纯反射，彻底不依赖 mixin。
 */
public class SkyHookHelper {

    private static final String FIELD_NAME = "hangingPlayers";

    @Nullable
    private static Field hangingPlayersField;

    private static boolean fieldResolved;

    @Nullable
    private static Field field() {
        if (!fieldResolved) {
            fieldResolved = true;
            try {
                Field f = PlayerSkyhookRenderer.class.getDeclaredField(FIELD_NAME);
                f.setAccessible(true);
                hangingPlayersField = f;
            } catch (Throwable ignored) {
                hangingPlayersField = null;
            }
        }
        return hangingPlayersField;
    }

    public static boolean isPlayerOnSkyHook(Player player) {
        Field f = field();
        if (f == null) {
            return false;
        }
        try {
            return f.get(null) instanceof Set<?> hanging && hanging.contains(player.getUUID());
        } catch (Throwable ignored) {
            return false;
        }
    }
}
