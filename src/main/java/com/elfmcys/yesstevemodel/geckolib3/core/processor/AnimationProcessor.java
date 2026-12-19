package com.elfmcys.yesstevemodel.geckolib3.core.processor;

import com.elfmcys.yesstevemodel.audio.AudioPlayerManager;
import com.elfmcys.yesstevemodel.geckolib3.core.AnimatableEntity;
import com.elfmcys.yesstevemodel.geckolib3.core.controller.BoneTransformProvider;
import com.elfmcys.yesstevemodel.geckolib3.core.controller.IAnimationController;
import com.elfmcys.yesstevemodel.geckolib3.core.event.predicate.AnimationEvent;
import com.elfmcys.yesstevemodel.geckolib3.core.manager.AnimationData;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.context.AnimationContext;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.storage.IForeignVariableStorage;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.storage.VariableStorage;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.util.StringPool;
import com.elfmcys.yesstevemodel.geckolib3.core.molang.value.IValue;
import com.elfmcys.yesstevemodel.geckolib3.core.snapshot.BoneTopLevelSnapshot;
import com.elfmcys.yesstevemodel.geckolib3.core.util.MathUtil;
import com.elfmcys.yesstevemodel.geckolib3.geo.animated.AnimatedGeoModel;
import com.elfmcys.yesstevemodel.molang.runtime.ExpressionEvaluator;
import com.elfmcys.yesstevemodel.molang.runtime.Struct;
import it.unimi.dsi.fastutil.ints.Int2ReferenceMaps;
import it.unimi.dsi.fastutil.ints.Int2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ReferenceMap;
import it.unimi.dsi.fastutil.objects.Object2ReferenceMaps;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

public class AnimationProcessor<TEntity extends Entity> {

    private static final int ROAMING_STRUCT_NAME = StringPool.computeIfAbsent("roaming");

    private final AnimatableEntity<TEntity> animatable;

    private final ReferenceArrayList<BoneTopLevelSnapshot> bones = new ReferenceArrayList<>();

    private Object2ReferenceMap<String, List<IValue>> initExpressions = Object2ReferenceMaps.emptyMap();

    private final Int2ReferenceOpenHashMap<BoneTopLevelSnapshot> boneById = new Int2ReferenceOpenHashMap<>();

    private final ArrayDeque<BoneTopLevelSnapshot> modelRendererList = new ArrayDeque<>();

    // 需要在其它控制器之后单独应用“缩放通道”的控制器（player.pre_parallel_*）：
    // 这些剪辑的缩放表达式是换装/换脸的骨骼可见性开关，必须最后应用才不会被常规动画覆盖；
    // 而它们的旋转/位移仍留在原位置，避免覆盖 main 的滑翔等状态姿态。
    private final java.util.List<IAnimationController<?>> deferredScaleControllers = new java.util.ArrayList<>();

    private final VariableStorage animationStorage = new VariableStorage();

    private final AudioPlayerManager audioPlayerManager = new AudioPlayerManager();

    private final RandomSource random = new XoroshiroRandomSource(RandomSupport.generateUniqueSeed());

    private final ConcurrentLinkedQueue<PendingExpression> pendingExpressions = new ConcurrentLinkedQueue<>();

    private float lastAudioTickTime = 0.0f;

    private boolean needsInit = false;

    public AnimationProcessor(AnimatableEntity<TEntity> animatable) {
        this.animatable = animatable;
    }

    public void tickAnimation(AnimationEvent<AnimatableEntity<TEntity>> event, AnimationContext<?> context, boolean z, boolean z2) {
        context.setStorage(this.animationStorage);
        context.setRandom(this.random);
        context.setAudioPlayerManager(this.audioPlayerManager);
        ExpressionEvaluator<AnimationContext<?>> evaluator = ExpressionEvaluator.evaluator(context);
        float seekTime = event.currentTick;
        if (seekTime - this.lastAudioTickTime >= 1200.0f) {
            this.audioPlayerManager.tick();
            this.lastAudioTickTime = seekTime;
        } else if (this.lastAudioTickTime > seekTime) {
            this.lastAudioTickTime = seekTime;
        }
        preProcess(evaluator);
        AnimationData manager = this.animatable.getAnimationData();
        int controllerCount = 0;
        int boneTransformCount = 0;
        boolean scaleFlushed = false;
        try {
            for (IAnimationController controller : manager.getAnimationControllers()) {
                String controllerName = controller.getName();
                // pre_parallel 的缩放通道要在 main 之后、parallel 之前应用：
                //   - 在 main 之前 → 换装开关被常规动画覆盖（真红/小黑点了没反应）
                //   - 在 parallel 之后 → 会把 parallel 的表情可见性又盖回去（三月七表情失效）
                // 旋转/位移仍留在原位（main 之前），否则会盖掉滑翔等状态姿态（鞘翅站桩）。
                if (!scaleFlushed && controllerName != null && controllerName.startsWith("player.parallel_")) {
                    flushDeferredScale(evaluator, seekTime);
                    scaleFlushed = true;
                }
                if (this.needsInit) {
                    controller.init(this.bones, this.initExpressions);
                }
                if (z) {
                    controller.process(event, evaluator, z2);
                    controllerCount++;
                }
                boolean deprecatedMode = controller.isDeprecatedMode();
                boolean deferScale = controllerName != null && controllerName.startsWith("player.pre_parallel_");
                if (deferScale) {
                    this.deferredScaleControllers.add(controller);
                }
                controller.forEachTransform(provider -> {
                    BoneTopLevelSnapshot snapshot = ((BoneTransformProvider) provider).getBoneTarget();
                    if (!snapshot.isCurrentlyRunningAnimation) {
                        snapshot.isCurrentlyRunningAnimation = true;
                        this.modelRendererList.add(snapshot);
                    }
                    ((BoneTransformProvider) provider).getRotation(evaluator).ifPresent(value -> {
                        Vector3f vector3f = snapshot.currentValue;
                        if (!snapshot.isCurrentlyRunningRotationAnimation) {
                            snapshot.isCurrentlyRunningRotationAnimation = true;
                            snapshot.rotation.set(0.0f, 0.0f, 0.0f);
                        }
                        snapshot.mostRecentResetRotationTick = seekTime;
                        if (deprecatedMode) {
                            vector3f.add(value);
                            snapshot.rotation.set(vector3f);
                        } else {
                            value.applyRotationBlendTo(snapshot.rotation, ((BoneTransformProvider) provider).getBoneTarget().bone.getInitialRotation());
                            vector3f.set(snapshot.rotation);
                        }
                    });
                    ((BoneTransformProvider) provider).getPosition(evaluator).ifPresent(value2 -> {
                        if (!snapshot.isCurrentlyRunningPositionAnimation) {
                            snapshot.isCurrentlyRunningPositionAnimation = true;
                            snapshot.position.set(0.0f, 0.0f, 0.0f);
                        }
                        snapshot.mostRecentResetPositionTick = seekTime;
                        value2.applyLinearBlendTo(snapshot.position);
                    });
                    if (!deferScale) {
                        ((BoneTransformProvider) provider).getScale(evaluator).ifPresent(value3 -> {
                            if (!snapshot.isCurrentlyRunningScaleAnimation) {
                                snapshot.isCurrentlyRunningScaleAnimation = true;
                                snapshot.scale.set(1.0f, 1.0f, 1.0f);
                            }
                            snapshot.mostRecentResetScaleTick = seekTime;
                            value3.applyLinearBlendTo(snapshot.scale);
                        });
                    }
                });
                boneTransformCount++;
            }
            // 兜底：若模型没有 parallel 控制器，则循环结束后再应用（保证开关仍然生效）
            if (!scaleFlushed) {
                flushDeferredScale(evaluator, seekTime);
            }
        } finally {
            this.deferredScaleControllers.clear();
        }
        this.needsInit = false;
        if (z) {
            Iterator<BoneTopLevelSnapshot> iterator = this.modelRendererList.iterator();
            while (iterator.hasNext()) {
                BoneTopLevelSnapshot topLevelSnapshot = iterator.next();
                boolean runningAnimation = false;
                if (topLevelSnapshot.isCurrentlyRunningRotationAnimation) {
                    runningAnimation = true;
                    topLevelSnapshot.isCurrentlyRunningRotationAnimation = false;
                    topLevelSnapshot.prevRotation = null;
                } else {
                    if (topLevelSnapshot.prevRotation == null) {
                        topLevelSnapshot.prevRotation = new Vector3f(topLevelSnapshot.rotation);
                    }
                    float percentageReset = (seekTime - topLevelSnapshot.mostRecentResetRotationTick) / manager.getResetSpeed();
                    if (percentageReset < 1.0f) {
                        runningAnimation = true;
                        MathUtil.nlerpEulerAngles(percentageReset, topLevelSnapshot.prevRotation, MathUtil.ZERO, topLevelSnapshot.bone.getInitialRotation(), topLevelSnapshot.rotation);
                    } else {
                        topLevelSnapshot.rotation.set(MathUtil.ZERO);
                    }
                }
                if (topLevelSnapshot.isCurrentlyRunningPositionAnimation) {
                    runningAnimation = true;
                    topLevelSnapshot.isCurrentlyRunningPositionAnimation = false;
                    topLevelSnapshot.prevPosition = null;
                } else {
                    if (topLevelSnapshot.prevPosition == null) {
                        topLevelSnapshot.prevPosition = new Vector3f(topLevelSnapshot.position);
                    }
                    float percentageReset = (seekTime - topLevelSnapshot.mostRecentResetPositionTick) / manager.getResetSpeed();
                    if (percentageReset < 1.0f) {
                        runningAnimation = true;
                        MathUtil.lerpValues(percentageReset, topLevelSnapshot.prevPosition, MathUtil.ZERO, topLevelSnapshot.position);
                    } else {
                        topLevelSnapshot.position.set(0.0f, 0.0f, 0.0f);
                    }
                }
                if (topLevelSnapshot.isCurrentlyRunningScaleAnimation) {
                    runningAnimation = true;
                    topLevelSnapshot.isCurrentlyRunningScaleAnimation = false;
                    topLevelSnapshot.prevScale = null;
                } else {
                    if (topLevelSnapshot.prevScale == null) {
                        topLevelSnapshot.prevScale = new Vector3f(topLevelSnapshot.scale);
                    }
                    float percentageReset = (seekTime - topLevelSnapshot.mostRecentResetScaleTick) / manager.getResetSpeed();
                    if (percentageReset < 1.0f) {
                        runningAnimation = true;
                        MathUtil.lerpValues(percentageReset, topLevelSnapshot.prevScale, MathUtil.ONE, topLevelSnapshot.scale);
                    } else {
                        topLevelSnapshot.scale.set(1.0f, 1.0f, 1.0f);
                    }
                }
                topLevelSnapshot.reset();
                if (!runningAnimation) {
                    topLevelSnapshot.isCurrentlyRunningAnimation = false;
                    iterator.remove();
                }
            }
        }
        context.setPlaybackFlags(null);
        context.setAnimationControllerContext(null);
        postProcess(evaluator);
    }

    /**
     * 应用被延后的 pre_parallel 缩放通道（换装/换脸的骨骼可见性）。
     * 时机：main 之后、parallel 之前——早于 main 会被常规动画覆盖，晚于 parallel 又会盖掉表情可见性。
     */
    private void flushDeferredScale(ExpressionEvaluator<AnimationContext<?>> evaluator, float seekTime) {
        if (this.deferredScaleControllers.isEmpty()) {
            return;
        }
        for (IAnimationController<?> deferred : this.deferredScaleControllers) {
            deferred.forEachTransform(provider -> {
                BoneTopLevelSnapshot snapshot = ((BoneTransformProvider) provider).getBoneTarget();
                // 只对“本帧还没被其它控制器缩放过”的骨骼生效：
                //   - 换装/换脸部件（Apron、Dress、眼镜等）只有 pre_parallel 会缩放 → 开关生效
                //   - 例如扫帚骨骼在 elytra_fly 里由 main 缩放 → 保留状态动画的值，不会被开关表达式盖掉
                if (snapshot.isCurrentlyRunningScaleAnimation) {
                    return;
                }
                if (!snapshot.isCurrentlyRunningAnimation) {
                    snapshot.isCurrentlyRunningAnimation = true;
                    this.modelRendererList.add(snapshot);
                }
                ((BoneTransformProvider) provider).getScale(evaluator).ifPresent(value3 -> {
                    if (!snapshot.isCurrentlyRunningScaleAnimation) {
                        snapshot.isCurrentlyRunningScaleAnimation = true;
                        snapshot.scale.set(1.0f, 1.0f, 1.0f);
                    }
                    snapshot.mostRecentResetScaleTick = seekTime;
                    value3.applyLinearBlendTo(snapshot.scale);
                });
            });
        }
        this.deferredScaleControllers.clear();
    }

    @Nullable
    public IBone getBone(int i) {        BoneTopLevelSnapshot renderer = this.boneById.get(i);
        return renderer != null ? renderer.bone : null;
    }

    public void reset() {
        this.boneById.clear();
        this.modelRendererList.clear();
        this.bones.clear();
        this.animationStorage.initialize(null);
        this.initExpressions = Object2ReferenceMaps.emptyMap();
        this.pendingExpressions.clear();
        this.audioPlayerManager.stopAll();
    }

    public void initBones(AnimatedGeoModel model, Object2ReferenceMap<String, List<IValue>> object2ReferenceMap) {
        reset();
        if (!model.bones().isEmpty()) {
            this.bones.ensureCapacity(model.bones().size());
            this.bones.add(null);
            int boneId = model.getGeoModel().bones.get(0).getBoneId();
            Int2ReferenceMaps.fastForEach(model.bones(), entry -> {
                BoneTopLevelSnapshot boneTopLevelSnapshot = new BoneTopLevelSnapshot(entry.getValue());
                this.boneById.put(entry.getValue().getBoneId(), boneTopLevelSnapshot);
                if (entry.getIntKey() == boneId) {
                    this.bones.set(0, boneTopLevelSnapshot);
                } else {
                    this.bones.add(boneTopLevelSnapshot);
                }
            });
        }
        this.needsInit = true;
        this.initExpressions = object2ReferenceMap;
    }

    public void setRoamingProperties(@Nullable Struct struct) {
        if (struct != null) {
            this.animationStorage.setScoped(ROAMING_STRUCT_NAME, struct);
        }
    }

    public boolean isDisabled() {
        return this.bones.isEmpty();
    }

    private void preProcess(ExpressionEvaluator<AnimationContext<?>> evaluator) {
        Iterator<PendingExpression> it = this.pendingExpressions.iterator();
        while (it.hasNext()) {
            PendingExpression next = it.next();
            if (next.executeBeforeAnimation) {
                postProcess(next, evaluator);
                it.remove();
            }
        }
    }

    private void postProcess(ExpressionEvaluator<AnimationContext<?>> evaluator) {
        Iterator<PendingExpression> it = this.pendingExpressions.iterator();
        while (it.hasNext()) {
            PendingExpression next = it.next();
            if (!next.executeBeforeAnimation) {
                postProcess(next, evaluator);
                it.remove();
            }
        }
    }

    private void postProcess(PendingExpression value, ExpressionEvaluator<AnimationContext<?>> evaluator) {
        String result;
        try {
            Object ret;
            try {
                evaluator.entity().setIsClientSide(value.isClientPlayer);
                ret = value.IValue.evalSafe(evaluator);
            } catch (Throwable th) {
                ret = result = "Error: " + th.getMessage();
                evaluator.entity().setIsClientSide(false);
            }
            if (value.callback == null) {
                evaluator.entity().setIsClientSide(false);
                return;
            }
            result = ret == null ? "null" : ret instanceof String ? "'" + ret + "'" : ret.toString();
            evaluator.entity().setIsClientSide(false);
            value.callback.accept(result);
        } catch (Throwable th2) {
            evaluator.entity().setIsClientSide(false);
            throw th2;
        }
    }

    public void execute(IValue value, boolean isClientPlayer, boolean executeBeforeAnimation, @Nullable Consumer<String> resultConsumer) {
        this.pendingExpressions.add(new PendingExpression(value, isClientPlayer, executeBeforeAnimation, resultConsumer));
    }

    public IForeignVariableStorage getPublicVariableStorage() {
        return this.animationStorage;
    }

    public void forEachPropertyName(Consumer<String> consumer) {
        this.animationStorage.forEachPropertyName(consumer);
    }

    private record PendingExpression(IValue IValue, boolean isClientPlayer, boolean executeBeforeAnimation,
                                     Consumer<String> callback) {
    }
}