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

public class TouhouMaidModelButton extends ModelButton {

    private final EntityMaid maid;

    public TouhouMaidModelButton(int x, int y, boolean isAuthLocked, PlayerPreviewEntity previewEntity, ModelAssembly modelAssembly, EntityMaid entityMaid) {
        super(x, y, isAuthLocked, previewEntity, modelAssembly);
        this.maid = entityMaid;
    }

    @Override
    public void onPress() {
        if (this.isStarred || this.maid == null) {
            return;
        }
        String modelId = this.modelIdHolder.getModelId();
        String textureName = this.modelIdHolder.getCurrentTextureName();
        if (modelId == null || textureName == null) {
            return;
        }
        Component component = ComponentUtil.getDisplayName(this.renderContext, modelId);
        MaidCapability cap = this.maid.getCapability(MaidCapabilityProvider.MAID_CAP);
        if (cap != null) {
            cap.setYsmModel(modelId, textureName);
        }
        // 必须发给服务端，TLM 的 YsmMaidModelPackage 处理器才会把模型写进女仆的同步数据/NBT。
        // 原实现这一行被注释掉了（因为 NetworkHandler.CHANNEL 是 TLM 1.16 时代的老 API），
        // 结果只改了本地假实体，服务器和其他玩家都看不到。
        PacketDistributor.sendToServer(new YsmMaidModelPackage(this.maid.getId(), modelId, textureName, component));
    }
}
