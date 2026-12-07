# 地图数据

- `china.json`：中国省级行政区 GeoJSON（含九段线 `100000_JD`；从 adcode 和九段线的写法看是阿里云 DataV.GeoAtlas 的数据）。
- `relief-china.jpg`：地形晕渲（灰度），来自 [Natural Earth](https://www.naturalearthdata.com/) 1:10m「Shaded Relief」`SR_HR.tif`（v3.2.0，**公有领域**，可自由使用，不需要署名）。
  2026-12-07 下载原图（21600×10800，每度 60 像素，WGS84 经纬度直角投影），用 `sips` 裁出 **东经 72°～136°、北纬 16°～54°**，3840×2280，存成 JPEG（质量 88）。
  代码里的范围写在 `src/components/a/baseMap.js` 的 `RELIEF`，改图要一起改。
