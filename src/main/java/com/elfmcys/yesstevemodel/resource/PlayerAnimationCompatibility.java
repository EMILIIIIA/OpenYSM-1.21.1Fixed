package com.elfmcys.yesstevemodel.resource;

import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel.RawAnimation;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel.RawAnimationFile;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel.RawBoneAnimation;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel.RawKeyframe;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel.RawMainEntity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class PlayerAnimationCompatibility {

    private static final List<String> LEG_BONES = List.of(
            "LeftLeg", "LeftLowerLeg", "LeftFoot", "RightLeg", "RightLowerLeg", "RightFoot");
    private static final Pattern SKIRT_BONE = Pattern.compile(
            "(?i)(?:skirt|dress|qunzi|weioqun)(?:[0-9]+|[_ .-].*)?");

    private PlayerAnimationCompatibility() {}

    static Map<String, List<RawBoneAnimation>> trackOverrides(RawMainEntity player, String fileName) {
        if (!fileName.equals("arm") && !fileName.equals("tac")) return Map.of();

        Map<String, String> parents = new HashMap<>();
        player.mainModel.bones.forEach(bone -> parents.put(bone.name, bone.parentName));
        Map<String, List<RawBoneAnimation>> overrides = new HashMap<>();
        RawAnimationFile file = player.animationFiles.get(fileName);
        if (fileName.equals("arm")) {
            preserveSwordGrip(file, parents, overrides, "hold_mainhand:sword", "swing:sword", "RightHand", "RightSword");
            preserveSwordGrip(file, parents, overrides, "hold_offhand:sword", "swing_offhand:sword", "LeftHand", "LeftSword");
        } else {
            RawAnimationFile main = player.animationFiles.get("main");
            if (main != null) {
                for (String gait : List.of("walk", "run")) {
                    completeTacGait(main.animations.get(gait), file.animations.get("tac:" + gait), parents, overrides);
                }
            }
        }
        return overrides;
    }

    private static void preserveSwordGrip(RawAnimationFile file, Map<String, String> parents,
                                          Map<String, List<RawBoneAnimation>> overrides, String holdName,
                                          String swingName, String hand, String sword) {
        if (!hand.equals(parents.get(sword))) return;

        RawAnimation hold = file.animations.get(holdName);
        RawAnimation swing = file.animations.get(swingName);
        RawBoneAnimation grip = track(hold, sword);
        RawBoneAnimation swingSword = track(swing, sword);
        if (grip == null || swingSword == null || swingSword.scale.isEmpty()) return;

        // Swing pauses the hold layer. Carry over only the static grip channels the swing omits.
        List<RawKeyframe> rotation = swingSword.rotation.isEmpty() && isStatic(grip.rotation)
                ? grip.rotation : swingSword.rotation;
        List<RawKeyframe> position = swingSword.position.isEmpty() && isStatic(grip.position)
                ? grip.position : swingSword.position;
        if (rotation == swingSword.rotation && position == swingSword.position) return;

        RawBoneAnimation replacement = new RawBoneAnimation();
        replacement.boneName = sword;
        replacement.rotation = rotation;
        replacement.position = position;
        replacement.scale = swingSword.scale;
        List<RawBoneAnimation> tracks = new ArrayList<>(swing.boneAnimations);
        tracks.set(tracks.indexOf(swingSword), replacement);
        overrides.put(swingName, tracks);
    }

    private static boolean isStatic(List<RawKeyframe> frames) {
        if (frames.size() != 1) return false;
        RawKeyframe frame = frames.getFirst();
        return frame.timestamp == 0 && !frame.hasPreData
                && Arrays.stream(frame.postData).allMatch(Number.class::isInstance);
    }

    private static void completeTacGait(RawAnimation run, RawAnimation tacRun, Map<String, String> parents,
                                       Map<String, List<RawBoneAnimation>> overrides) {
        if (run == null || tacRun == null || run.length != tacRun.length || run.loopMode != tacRun.loopMode) return;

        // Only reuse the skirt motion when both clips use the same strides and timing.
        for (String name : LEG_BONES) {
            RawBoneAnimation base = track(run, name);
            RawBoneAnimation gun = track(tacRun, name);
            if (base == null || gun == null || base.rotation.isEmpty()
                    || !sameFrames(base.rotation, gun.rotation)
                    || !sameFrames(base.position, gun.position)
                    || !sameFrames(base.scale, gun.scale)) return;
        }
        List<RawBoneAnimation> tracks = new ArrayList<>(tacRun.boneAnimations);
        for (RawBoneAnimation bone : run.boneAnimations) {
            if (track(tacRun, bone.boneName) == null && isSkirtBone(bone.boneName, parents)) {
                tracks.add(bone);
            }
        }
        if (tracks.size() != tacRun.boneAnimations.size()) overrides.put(tacRun.name, tracks);
    }

    private static boolean isSkirtBone(String bone, Map<String, String> parents) {
        Set<String> visited = new HashSet<>();
        for (String name = bone; name != null && visited.add(name); name = parents.get(name)) {
            if (SKIRT_BONE.matcher(name).matches()) return true;
        }
        return false;
    }

    private static RawBoneAnimation track(RawAnimation clip, String bone) {
        if (clip != null) {
            for (RawBoneAnimation track : clip.boneAnimations) {
                if (track.boneName.equals(bone)) return track;
            }
        }
        return null;
    }

    private static boolean sameFrames(List<RawKeyframe> first, List<RawKeyframe> second) {
        if (first.size() != second.size()) return false;
        for (int i = 0; i < first.size(); i++) {
            RawKeyframe a = first.get(i);
            RawKeyframe b = second.get(i);
            if (a.timestamp != b.timestamp || a.interpolationMode != b.interpolationMode
                    || a.hasPreData != b.hasPreData || !Arrays.equals(a.postData, b.postData)
                    || (a.hasPreData && !Arrays.equals(a.preData, b.preData))) return false;
        }
        return true;
    }
}
