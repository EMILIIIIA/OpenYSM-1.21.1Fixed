package com.elfmcys.yesstevemodel.client.compat.gun.tacz;

import com.elfmcys.yesstevemodel.client.compat.gun.tacz.event.GunFireReloadEvent;
import com.elfmcys.yesstevemodel.client.entity.CustomPlayerEntity;
import com.elfmcys.yesstevemodel.client.entity.LivingAnimatable;
import com.elfmcys.yesstevemodel.geckolib3.geo.animated.AnimatedGeoModel;
import com.elfmcys.yesstevemodel.geckolib3.core.AnimatableEntity;
import com.elfmcys.yesstevemodel.geckolib3.core.builder.Animation;
import com.elfmcys.yesstevemodel.geckolib3.core.builder.ILoopType;
import com.elfmcys.yesstevemodel.geckolib3.core.keyframe.BoneAnimation;
import com.elfmcys.yesstevemodel.geckolib3.core.event.predicate.AnimationEvent;
import com.elfmcys.yesstevemodel.geckolib3.core.enums.PlayState;
import com.elfmcys.yesstevemodel.geckolib3.util.RenderUtils;
import com.mojang.blaze3d.vertex.PoseStack;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.item.GunTabType;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.client.model.functional.MuzzleFlashRender;
import com.tacz.guns.client.model.functional.ShellRender;
import com.tacz.guns.resource.index.CommonGunIndex;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.NeoForge;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

public class TacAnimHandler {
    private static final Set<String> GENERIC_RUN_BONES = Set.of(
            "Root", "LeftLeg", "LeftLowerLeg", "LeftFoot", "RightLeg", "RightLowerLeg", "RightFoot");
    TacAnimHandler() {
    }

    public static boolean isTaczGunItem(ItemStack stack) {
        return stack.getItem() instanceof IGun;
    }

    public static void clearGunState() {
        NeoForge.EVENT_BUS.register(new GunFireReloadEvent());
    }

    public static boolean isTaczGunInHand(ItemStack stack) {
        return false;
    }

    public static void applyTaczGunTransform(ItemStack stack, AnimatedGeoModel model, LivingEntity entity, PoseStack poseStack, int packedLightIn, float partialTicks) {
        IGun iGunOrNull = IGun.getIGunOrNull(stack);
        if (iGunOrNull == null) {
            return;
        }
        TimelessAPI.getCommonGunIndex(iGunOrNull.getGunId(stack)).ifPresent(commonGunIndex -> {
            String type = commonGunIndex.getType();
            ItemRenderer itemRenderer = Minecraft.getInstance().getItemRenderer();
            if (isGunType(type, GunTabType.PISTOL) && !model.tacPistolBones().isEmpty()) {
                RenderUtils.prepMatrixForLocator(poseStack, model.tacPistolBones());
                poseStack.translate(0.0d, -0.125d, 0.0d);
                poseStack.scale(0.65f, 0.65f, 0.65f);
                poseStack.mulPose(com.mojang.math.Axis.YP.rotationDegrees(-90.0f));
                poseStack.mulPose(com.mojang.math.Axis.ZP.rotationDegrees(90.0f));
                itemRenderer.renderStatic(stack, ItemDisplayContext.FIXED, packedLightIn, OverlayTexture.NO_OVERLAY, poseStack, Minecraft.getInstance().renderBuffers().bufferSource(), entity.level(), entity.getId());
            }
            if (!isGunType(type, GunTabType.PISTOL) && !model.tacRifleBones().isEmpty()) {
                RenderUtils.prepMatrixForLocator(poseStack, model.tacRifleBones());
                poseStack.scale(0.65f, 0.65f, 0.65f);
                poseStack.mulPose(com.mojang.math.Axis.YP.rotationDegrees(-180.0f));
                itemRenderer.renderStatic(stack, ItemDisplayContext.FIXED, packedLightIn, OverlayTexture.NO_OVERLAY, poseStack, Minecraft.getInstance().renderBuffers().bufferSource(), entity.level(), entity.getId());
            }
        });
    }

    public static PlayState handleTaczHandAnim(AnimationEvent<? extends AnimatableEntity<? extends LivingEntity>> event, InteractionHand hand) {
        if (hand == InteractionHand.MAIN_HAND) {
            return playLoopAnimation(event, "tac:mainhand:grenade");
        }
        return playLoopAnimation(event, "tac:offhand:grenade");
    }

    public static PlayState handleTaczAnimState(AnimationEvent<? extends AnimatableEntity<? extends LivingEntity>> event, String animation, ILoopType loopType) {
        AnimatableEntity<?> animatable = event.getAnimatable();
        String tacName = "tac:" + animation;
        Animation tacAnimation = animatable.getAnimation(tacName);
        if (tacAnimation == null || ("run".equals(animation) && animatable instanceof CustomPlayerEntity
                && shouldKeepModelRun(animatable.getAnimation(animation), tacAnimation))) {
            return setAnimationAndContinue(event, animation, loopType);
        }
        if ("climb".equals(animation) || "climbing".equals(animation)) {
            return playProneAnimation(event, tacName, loopType, true);
        }
        return setAnimationAndContinue(event, tacName, loopType);
    }

    static boolean shouldKeepModelRun(@Nullable Animation modelRun, Animation tacRun) {
        // The generic TaCZ clip animates just the legs and root. Preserve an authored run that
        // also drives other bones, so the legs and clothing retain their matched timing.
        // The separate hold_mainhand controller still supplies the weapon-specific upper-body pose.
        return modelRun != null && !modelRun.isFromPrimaryAssembly
                && tacRun.boneAnimations.stream().filter(TacAnimHandler::hasTransform)
                        .allMatch(bone -> GENERIC_RUN_BONES.contains(bone.boneName))
                && modelRun.boneAnimations.stream().filter(TacAnimHandler::hasTransform)
                        .anyMatch(bone -> !GENERIC_RUN_BONES.contains(bone.boneName));
    }

    private static boolean hasTransform(BoneAnimation bone) {
        return !bone.rotationKeyFrames.isEmpty() || !bone.positionKeyFrames.isEmpty() || !bone.scaleKeyFrames.isEmpty();
    }

    public static PlayState handleTaczGunHold(AnimationEvent<? extends LivingAnimatable<?>> event, ItemStack stack) {
        IGun iGunOrNull = IGun.getIGunOrNull(stack);
        if (iGunOrNull == null) {
            return PlayState.STOP;
        }
        Optional<CommonGunIndex> commonGunIndex = TimelessAPI.getCommonGunIndex(iGunOrNull.getGunId(stack));
        if (commonGunIndex.isEmpty()) {
            return PlayState.STOP;
        }
        String type = commonGunIndex.get().getType();
        LivingEntity livingEntity = ((LivingAnimatable<?>) event.getAnimatable()).getEntity();
        IGunOperator iGunOperatorFromLivingEntity = IGunOperator.fromLivingEntity(livingEntity);
        if (isProne(livingEntity)) {
            String prefix = isCrawling(event) ? "tac:climb:" : "tac:climbing:";
            String name = resolveGunAnimation(event, type, prefix);
            return playProneAnimation(event, name, ILoopType.EDefaultLoopTypes.LOOP, true);
        }
        if (iGunOperatorFromLivingEntity.getSynAimingProgress() > 0.0f) {
            return playGunAnimation(event, type, "tac:aim:");
        }
        if (livingEntity.onGround() && livingEntity.isSprinting()) {
            return playGunAnimation(event, type, "tac:run:");
        }
        return playGunAnimation(event, type, "tac:hold:");
    }

    public static PlayState handleTaczGunAction(AnimationEvent<? extends LivingAnimatable<?>> event, ItemStack stack) {
        IGun iGunOrNull = IGun.getIGunOrNull(stack);
        if (iGunOrNull == null) {
            return PlayState.STOP;
        }
        Optional<CommonGunIndex> commonGunIndex = TimelessAPI.getCommonGunIndex(iGunOrNull.getGunId(stack));
        if (commonGunIndex.isEmpty()) {
            return PlayState.STOP;
        }
        String type = commonGunIndex.get().getType();
        LivingEntity livingEntity = ((LivingAnimatable<?>) event.getAnimatable()).getEntity();
        IGunOperator gunOperator = IGunOperator.fromLivingEntity(livingEntity);
        long synShootCoolDown = gunOperator.getSynShootCoolDown();
        if (livingEntity instanceof IClientPlayerGunOperator) {
            synShootCoolDown = Math.max(synShootCoolDown, ((IClientPlayerGunOperator) livingEntity).getClientShootCoolDown());
        }
        if (event.getAnimatable().isExtraRenderFlag()) {
            playLoopAnimation(event, "empty");
        }
        event.getAnimatable().setExtraRenderFlag(false);
        boolean prone = isProne(livingEntity);
        ILoopType once = ILoopType.EDefaultLoopTypes.PLAY_ONCE;
        if (gunOperator.getSynReloadState().getCountDown() > 0.0f) {
            String name = resolveGunAnimation(event, type, "tac:reload:");
            return prone ? playProneAnimation(event, name, once, false) : setAnimationAndContinue(event, name, once);
        }
        if (gunOperator.getSynMeleeCoolDown() > 0.0f) {
            String name = resolveGunAnimation(event, type, "tac:melee:");
            return prone ? playProneAnimation(event, name, once, false) : setAnimationAndContinue(event, name, once);
        }
        if (synShootCoolDown > 0) {
            if (prone) {
                String prefix = isCrawling(event) ? "tac:climb:fire:" : "tac:climbing:fire:";
                String proneFire = resolveGunAnimation(event, type, prefix);
                if (event.getAnimatable().getAnimation(proneFire) != null) {
                    return playProneAnimation(event, proneFire, once, true);
                }
            }
            String prefix = gunOperator.getSynAimingProgress() > 0.0f ? "tac:aim:fire:" : "tac:hold:fire:";
            String name = resolveGunAnimation(event, type, prefix);
            return prone ? playProneAnimation(event, name, once, false) : setAnimationAndContinue(event, name, once);
        }
        return PlayState.CONTINUE;
    }

    private static boolean isProne(LivingEntity entity) {
        return !entity.isSwimming() && entity.getPose() == Pose.SWIMMING;
    }

    private static boolean isCrawling(AnimationEvent<?> event) {
        return Math.abs(event.getLimbSwingAmount()) > 0.05d;
    }

    private static PlayState playProneAnimation(AnimationEvent<?> event, String name, ILoopType loop, boolean useOriginal) {
        String variant = TaczProneAnimations.variantName(name);
        if (event.getAnimatable().getAnimation(variant) != null) {
            return setAnimationAndContinue(event, variant, loop);
        }
        return useOriginal ? setAnimationAndContinue(event, name, loop) : PlayState.STOP;
    }

    public static void handleTaczSound(LivingEntity entity) {
        if (entity.equals(Minecraft.getInstance().player)) {
            MuzzleFlashRender.isSelf = true;
            ShellRender.isSelf = true;
        }
    }

    public static void clearTaczSound() {
        MuzzleFlashRender.isSelf = false;
        ShellRender.isSelf = false;
    }

    @Nullable
    public static ResourceLocation getTaczGunTexture(ItemStack stack) {
        IGun iGunOrNull = IGun.getIGunOrNull(stack);
        if (iGunOrNull == null) {
            return null;
        }
        return iGunOrNull.getGunId(stack);
    }

    @NotNull
    private static PlayState playGunAnimation(AnimationEvent<? extends LivingAnimatable<?>> event, String str, String str2) {
        return playGunAnimationWithMode(event, str, str2, ILoopType.EDefaultLoopTypes.LOOP);
    }

    @NotNull
    private static PlayState playGunAnimationWithMode(AnimationEvent<? extends LivingAnimatable<?>> event,
                                                      String type, String prefix, ILoopType loopType) {
        return setAnimationAndContinue(event, resolveGunAnimation(event, type, prefix), loopType);
    }

    private static String resolveGunAnimation(AnimationEvent<? extends LivingAnimatable<?>> event,
                                              String type, String prefix) {
        var animatable = event.getAnimatable();
        ConditionTAC tac = animatable.getModelConfig().getTAC();
        if (tac != null) {
            String custom = tac.doTest(animatable.getEntity().getMainHandItem(), prefix);
            if (StringUtils.isNotBlank(custom) && animatable.getAnimation(custom) != null) return custom;
        }
        if (isGunType(type, GunTabType.PISTOL)) return prefix + "pistol";
        if (isGunType(type, GunTabType.RPG)) return prefix + "rpg";
        return prefix + "rifle";
    }

    @NotNull
    private static PlayState playLoopAnimation(AnimationEvent<?> event, String animation) {
        return setAnimationAndContinue(event, animation, ILoopType.EDefaultLoopTypes.LOOP);
    }

    @NotNull
    private static PlayState setAnimationAndContinue(AnimationEvent<?> event, String animation, ILoopType loopType) {
        event.getController().setAnimation(animation, loopType);
        return PlayState.CONTINUE;
    }

    private static boolean isGunType(String str, GunTabType gunTabType) {
        return str.equals(gunTabType.name().toLowerCase(Locale.ENGLISH));
    }
}