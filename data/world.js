/*
 * 唯一需要手改的数据文件。
 * 这是“示例世界”，用来把页面跑起来，不是新世界的成果；开新世界后整份替换它。
 * 字段速查见 README.md 或页面里的「说明」。
 */
window.WORLD = {
  meta: {
    name: "示例世界（演示）",
    version: "1.21.1",
    seed: "",
    updated: "2026-12-23",
    demo: true,
    note: "这份文件里全是演示数据：用来验证站牌、换乘、路线和图鉴。开新世界后请整份替换。"
  },

  places: [
    // id 是稳定引用，不改名；显示名可以随便改。
    { id: "harbor", name: "晴湾", kind: "station", status: "built", x: 0, y: 64, z: 0, summary: "示例换乘站：01、02 号线在此相遇。" },
    { id: "bakery", name: "麦香工坊", kind: "station", status: "built", x: 96, y: 64, z: 0, summary: "示意站，用来展示普通中间站。" },
    { id: "library", name: "星图小屋", kind: "station", status: "built", x: -192, y: 64, z: 0, summary: "示例换乘站：已建成的 01 号线与规划中的 03 号线在此相遇。" },
    { id: "ranch", name: "风车牧场", kind: "station", status: "built", x: -320, y: 66, z: 0, summary: "01 号线西端终点。" },
    { id: "garden", name: "云朵花园", kind: "station", status: "built", x: 0, y: 66, z: -192, summary: "02 号线北端终点。" },
    { id: "observatory", name: "观星台", kind: "station", status: "built", x: 0, y: 88, z: 192, summary: "示例换乘站：02 号线与规划中的 03 号线在此相遇。" },
    { id: "bridge", name: "回声桥", kind: "station", status: "built", x: 0, y: 72, z: 320, summary: "02 号线南端终点。" },
    { id: "museum", name: "方块博物馆", kind: "station", status: "planned", x: -192, y: 70, z: 192, summary: "还在规划中的站；所以 03 号线整体画成虚线。" },
    { id: "wishwell", name: "许愿井", kind: "landmark", status: "built", x: 64, y: 65, z: 48, summary: "一个不在线路上的地点，用来展示图鉴和位置图也会收录建筑/地标。" }
  ],

  lines: [
    {
      id: "01",
      name: "樱糖线",
      color: "#ef7c8e",
      status: "built",
      stations: ["harbor", "bakery", "library", "ranch"]
    },
    {
      id: "02",
      name: "晴空线",
      color: "#55b7d4",
      status: "built",
      stations: ["garden", "harbor", "observatory", "bridge"]
    },
    {
      id: "03",
      name: "星轨线",
      color: "#8e8fe0",
      status: "planned",
      stations: ["library", "museum", "observatory"]
    }
  ],

  // 线路图（示意图）的手工坐标，单位任意，不要求与真实坐标成比例。
  // 留空或删掉某个地点会使用自动排布草稿；label 可填 top / bottom / left / right。
  layout: {
    harbor: { x: 0, y: 0, label: "right" },
    bakery: { x: -1.5, y: 0, label: "top" },
    library: { x: -3, y: 0, label: "top" },
    ranch: { x: -5, y: 0, label: "top" },
    garden: { x: 0, y: -3, label: "right" },
    observatory: { x: 0, y: 3, label: "right" },
    bridge: { x: 0, y: 5, label: "right" },
    museum: { x: -3, y: 3, label: "left" }
  },

  // 真实位置图。image 可填相对路径（如 assets/world-map.png）或 https 地址；
  // bounds 是这张图片覆盖的 X/Z 范围。没有图片时只画等比例的坐标网格。
  map: {
    image: "",
    bounds: { minX: -400, maxX: 120, minZ: -280, maxZ: 400 }
  }
};
