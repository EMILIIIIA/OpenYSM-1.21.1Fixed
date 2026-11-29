package com.elfmcys.yesstevemodel.client.gui.button;

import com.elfmcys.yesstevemodel.client.compat.touhoulittlemaid.capability.MaidCapability;
import com.elfmcys.yesstevemodel.client.compat.touhoulittlemaid.capability.MaidCapabilityProvider;
import com.elfmcys.yesstevemodel.client.entity.PlayerPreviewEntity;
import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import com.elfmcys.yesstevemodel.util.ComponentUtil;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.network.message.YsmMaidModelPackage;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

public class TouhouMaidTextureButton extends TextureButton {

    private final EntityMaid maid;

    private final int index;

    @Nullable
    private String textureId;

    @Nullable
    private String textureName;

    @Nullable
    private Component displayComponent;

    public TouhouMaidTextureButton(int x, int y, PlayerPreviewEntity previewEntity, EntityMaid entityMaid, int textureIndex, ModelAssembly modelAssembly) {
        super(x, y, previewEntity, modelAssembly);
        // 这个假实体只是为了本地预览 setYsmModel，真正的落库是下面发给服务端的包
        this.maid = new EntityMaid(entityMaid.level());
        this.maid.setIsYsmModel(true);
        this.maid.setOnGround(true);
        this.index = entityMaid.getId();
        MaidCapability cap = entityMaid.getCapability(MaidCapabilityProvider.MAID_CAP);
        if (cap == null) {
            return;
        }
        ModelAssembly capModel = cap.getModelAssembly();
        String capModelId = cap.getModelId();
        if (capModel == null || capModelId == null) {
            return;
        }
        this.textureId = capModelId;
        this.displayComponent = ComponentUtil.getDisplayName(capModel, capModelId);
        this.textureName = capModel.getAnimationBundle().getTextures().getKeyAt(textureIndex);
        if (this.textureName == null) {
            return;
        }
        this.maid.setYsmModel(this.textureId, this.textureName, this.displayComponent);
        previewEntity.initModelWithTexture(this.textureId, this.textureName);
    }

    @Override
    public void onPress() {
        if (this.textureId == null || this.textureName == null || this.displayComponent == null) {
            return;
        }
        this.maid.setYsmModel(this.textureId, this.textureName, this.displayComponent);
        // 同 TouhouMaidModelButton：必须发给服务端才会真正生效（原实现被注释掉了）
        PacketDistributor.sendToServer(new YsmMaidModelPackage(this.index, this.textureId, this.textureName, this.displayComponent));
    }
}
