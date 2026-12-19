package com.elfmcys.yesstevemodel.client.compat.gun.tacz;

import com.elfmcys.yesstevemodel.geckolib3.core.builder.Animation;
import com.elfmcys.yesstevemodel.geckolib3.core.keyframe.BoneAnimation;
import com.elfmcys.yesstevemodel.geckolib3.core.keyframe.bone.BoneKeyFrame;
import com.elfmcys.yesstevemodel.geckolib3.core.event.ParticleEventKeyFrame;
import com.elfmcys.yesstevemodel.geckolib3.core.keyframe.event.EventKeyFrame;
import com.elfmcys.yesstevemodel.geckolib3.geo.render.built.GeoModel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class TaczProneAnimations {

    private static final String PREFIX = "ysm.internal.tacz_prone/";
    private static final Set<String> ARM_ROOTS = Set.of("Arm", "LeftArm", "RightArm");

    private TaczProneAnimations() {}

    public static boolean isVariant(String name) {
        return name.startsWith(PREFIX);
    }

    static String variantName(String name) {
        return PREFIX + name;
    }

    public static void prepare(GeoModel model, Map<String, Animation> animations) {
        if (model.bakedBones == null || model.bakedBones.isEmpty()) return;

        Map<String, GeoModel.BakedBone> bones = new HashMap<>();
        for (GeoModel.BakedBone bone : model.bakedBones) bones.put(bone.name, bone);

        Map<String, Animation> variants = new HashMap<>();
        for (var entry : animations.entrySet()) {
            String name = entry.getKey();
            if (!name.startsWith("tac:")) continue;

            Animation clip = entry.getValue();
            String variant = variantName(name);
            String crawl = crawlState(name);
            if (crawl != null) {
                Animation base = animations.get(crawl);
                if (base != null && !base.isFromPrimaryAssembly) {
                    boolean staticOnly = name.contains(":fire");
                    if (staticOnly || base.animationLength == clip.animationLength) {
                        List<BoneAnimation> tracks = withHairTracks(model, bones, clip, base, staticOnly);
                        if (tracks != null) variants.put(variant, copy(clip, tracks));
                    }
                }
            } else if (isStandingAction(name)) {
                // The standing fallback supplies the gun motion only. Leave the prone body,
                // head, legs and hair to the locomotion and hold layers already running.
                List<BoneAnimation> tracks = clip.boneAnimations.stream()
                        .filter(track -> hasAncestor(model, bones.get(track.boneName), ARM_ROOTS))
                        .toList();
                if (!tracks.isEmpty()) variants.put(variant, copy(clip, tracks));
            }
        }
        animations.putAll(variants);
    }

    private static String crawlState(String name) {
        if (name.equals("tac:climbing") || name.startsWith("tac:climbing:") || name.startsWith("tac:climbing$")) return "climbing";
        if (name.equals("tac:climb") || name.startsWith("tac:climb:") || name.startsWith("tac:climb$")) return "climb";
        return null;
    }

    private static boolean isStandingAction(String name) {
        return name.startsWith("tac:hold:fire:") || name.startsWith("tac:hold:fire$")
                || name.startsWith("tac:aim:fire:") || name.startsWith("tac:aim:fire$")
                || name.startsWith("tac:reload:") || name.startsWith("tac:reload$")
                || name.startsWith("tac:melee:") || name.startsWith("tac:melee$");
    }

    private static List<BoneAnimation> withHairTracks(GeoModel model, Map<String, GeoModel.BakedBone> bones,
                                                       Animation clip, Animation base, boolean staticOnly) {
        List<BoneAnimation> tracks = new ArrayList<>(clip.boneAnimations);
        Map<String, Integer> indices = new HashMap<>();
        for (int i = 0; i < tracks.size(); i++) indices.put(tracks.get(i).boneName, i);

        boolean changed = false;
        for (BoneAnimation source : base.boneAnimations) {
            if (!isHairBone(model, bones.get(source.boneName))) continue;

            Integer index = indices.get(source.boneName);
            BoneAnimation existing = index == null ? null : tracks.get(index);
            List<BoneKeyFrame> rotation = complete(existing == null ? List.of() : existing.rotationKeyFrames,
                    source.rotationKeyFrames, staticOnly);
            List<BoneKeyFrame> position = complete(existing == null ? List.of() : existing.positionKeyFrames,
                    source.positionKeyFrames, staticOnly);
            List<BoneKeyFrame> scale = complete(existing == null ? List.of() : existing.scaleKeyFrames,
                    source.scaleKeyFrames, staticOnly);
            if (existing == null ? rotation.isEmpty() && position.isEmpty() && scale.isEmpty()
                    : rotation == existing.rotationKeyFrames && position == existing.positionKeyFrames
                            && scale == existing.scaleKeyFrames) continue;

            BoneAnimation merged = new BoneAnimation(source.boneName, rotation, position, scale);
            if (index == null) tracks.add(merged);
            else tracks.set(index, merged);
            changed = true;
        }
        return changed ? tracks : null;
    }

    private static List<BoneKeyFrame> complete(List<BoneKeyFrame> authored, List<BoneKeyFrame> fallback,
                                               boolean staticOnly) {
        if (!authored.isEmpty() || fallback.isEmpty()) return authored;
        if (staticOnly && (fallback.size() != 1 || fallback.getFirst().startTick != 0)) return authored;
        return fallback;
    }

    private static boolean isHairBone(GeoModel model, GeoModel.BakedBone bone) {
        boolean hair = false;
        for (int remaining = model.bakedBones.size(); bone != null && remaining > 0; remaining--) {
            String name = bone.name.toLowerCase(Locale.ROOT);
            if (name.equals("head") || name.equals("allhead")) return hair;
            hair |= name.contains("hair") || name.contains("头发") || name.contains("頭髮")
                    || name.contains("刘海") || name.contains("瀏海");
            bone = parent(model, bone);
        }
        return false;
    }

    private static boolean hasAncestor(GeoModel model, GeoModel.BakedBone bone, Set<String> names) {
        for (int remaining = model.bakedBones.size(); bone != null && remaining > 0; remaining--) {
            if (names.contains(bone.name)) return true;
            bone = parent(model, bone);
        }
        return false;
    }

    private static GeoModel.BakedBone parent(GeoModel model, GeoModel.BakedBone bone) {
        int index = bone.parentIdx;
        return index >= 0 && index < model.bakedBones.size() ? model.bakedBones.get(index) : null;
    }

    @SuppressWarnings("unchecked")
    private static Animation copy(Animation source, List<BoneAnimation> tracks) {
        return new Animation(source.animationName, source.animationLength, source.loop, source.unKnowData1, source.unKnowData2,
                source.blendWeight, source.override, tracks.toArray(BoneAnimation[]::new),
                source.soundKeyFrames.toArray(EventKeyFrame[]::new),
                source.particleKeyFrames.toArray(ParticleEventKeyFrame[]::new),
                source.customInstructionKeyframes.toArray(EventKeyFrame[]::new));
    }
}
