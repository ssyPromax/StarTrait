# StarTrait — 安卓实景 AR 星空与 Tycho-2 深空照片盲解识星应用

**StarTrait** 是一款基于 **Kotlin + Jetpack Compose + CameraX** 开发的原生安卓天文观星与星野/深空照片自动盲解识星软件，现已完整整合来自 [StarTools](https://github.com/ssyPromax/StarTools) 的 **Tycho-2 星表、Stellarium 中国传统星官映射、Roman 1987 官方星座边界与抗云雾滤波算法**：

## 核心特性

1. **手机后置摄像头实景 AR 星空（主界面）**
   - 调用手机后置摄像头实时取景，融合旋转矢量传感器 $SO(3)$ 正交平滑、GPS 定位与本地恒星时（LST），在真实夜空画面上叠加 **Stellarium 全天 88 星座连线、星座中英文名称、亮星中文名与地平方位标尺**。
   - 支持**双指缩放视场（24°~95°）**、**手势环视 / 陀螺仪追踪一键回正**、**寻星引导箭头**、**红光护眼模式**及点选查看 `TYC` / `HIP` 编号与 Ballesteros 色温光谱。

2. **上传星空照片离线盲解识星（Tycho-2 深度加持）**
   - **327,962 颗 Tycho-2 + 补齐亮星空间索引（`tycho2_v10.bin`）**：采用 16 字节零拷贝 `5°×5°` 球面分块索引（覆盖至 **10.0 等**深空暗星，仅占 5.01 MB），结合 **4,208 条中国传统星官/增星 `TYC` 映射**与 **Roman (1987) B1875 岁差精确 IAU 88 星座边界表**。
   - **抗云雾与多重伪影剔除**：融合局部双包络树影缝隙剔除、局部圆环鲁棒 MAD 去云对比度门限、对径亮线抑制与二阶矩特征值偏心率滤波，自动排除**云雾干扰、树叶缝隙亮斑、模糊噪斑与飞机/卫星亮线**，并支持失焦低对比度图片二次多尺度恢复。
   - **四尺度几何四边形哈希 + 贝叶斯似然盲解**：覆盖广角手机镜头（60°~90°）至长焦深空窄视场（6°~20°），解算后通过 `Tycho2Catalog.queryCone` 毫秒级匹配全图亮星与 6~10 等 `TYC` 深空恒星。
   - **1x~6x 双指缩放防重叠星图查看器**：低倍率优先展示传统中文星名，放大后渐进展开密集星群与 `TYC xxxx-xxxx-x` 编号，支持按星座一键筛选。

## 编译与测试

```powershell
.\gradlew.bat testDebugUnitTest assembleRelease
```

## Contributors / 贡献者

<table>
  <tr>
    <td align=center>
      <a href=https://github.com/ssyPromax>
        <img src=https://avatars.githubusercontent.com/u/177380592?v=4&s=80 width=64 height=64 alt=ssyPromax /><br />
        <sub><b>ssyPromax</b></sub>
      </a>
    </td>
    <td align=center>
      <a href=https://github.com/google-antigravity>
        <img src=https://avatars.githubusercontent.com/u/242056456?v=4&s=80 width=64 height=64 alt=Antigravity /><br />
        <sub><b>Antigravity</b></sub>
      </a>
    </td>
    <td align=center>
      <a href=https://github.com/codex>
        <img src=https://avatars.githubusercontent.com/u/267193182?v=4&s=80 width=64 height=64 alt=Codex /><br />
        <sub><b>Codex</b></sub>
      </a>
    </td>
  </tr>
</table>
