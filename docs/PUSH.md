# 推送说明

本机上传带宽很低（实测约 76–97 KB/s，下载却有 1.8 MB/s），所以：

- 仓库里的**大二进制**（`libs/*.jar`、`dist/*.jar`）一律不入库
- 上游历史里曾提交的 19 MB `libs/create-1.20.1-6.0.8.jar` 已在初始化时剔除
  （基线提交是无父提交，历史从零开始）
- 首次推送整包 16.8 MB 约需 3–4 分钟，中途容易被截断；截断时 GitHub 会报
  `remote: fatal: did not receive expected object ...` / `remote unpack failed: index-pack failed`

## 推送命令

直连 GitHub 的 HTTPS 上传会卡在凭据/传输；实测可用下面这条（走本地代理 + HTTP/1.1 + 分块传输）：

```powershell
git -c http.proxy=http://127.0.0.1:7897 `
    -c https.proxy=http://127.0.0.1:7897 `
    -c http.version=HTTP/1.1 `
    -c credential.interactive=false `
    push -u origin main --progress
```

如果失败并报 `did not receive expected object`，就是包被截断了，重跑同一条命令即可
（GitHub 端不会留下半成品）。

## SSH 备用

`~/.ssh/config` 已把 `github.com` 指向 `ssh.github.com:443`（部分网络下 22 端口会被干扰）：

```
Host github.com
  HostName ssh.github.com
  Port 443
  User git
  IdentityFile ~/.ssh/id_ed25519
  IdentitiesOnly yes
  ServerAliveInterval 15
  ServerAliveCountMax 6
  StrictHostKeyChecking accept-new
```

## 远端

| 名称 | 地址 |
|---|---|
| `origin` | https://github.com/EMILIIIIA/OpenYSM-1.21.1Fixed |
| `upstream` | https://github.com/melon-444/OpenYSM-1.21.1Port |
