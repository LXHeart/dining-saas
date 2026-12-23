/**
 * Mock 数据 —— 字段严格对齐《点餐SaaS系统-接口清单-v4》与 DDL v4。
 *
 * <p>两条约定：
 * <ol>
 *   <li><b>金额一律是「分」的整数</b>（DDL 里是 BIGINT），展示时才转元；</li>
 *   <li>切真接口时，这份数据的结构就是响应的结构 —— 后端只要按同一份契约返回，
 *       前端不用改一行。</li>
 * </ol>
 *
 * <p>菜品图用 emoji + 渐变色占位，不依赖网络图片，离线也能预览。
 */

/* ==================== 门店 ==================== */

export const shop = {
  shopId: 1001,
  merchantId: 1,
  name: '蜀香小馆 · 望京店',
  status: 1, // 1 营业中 / 2 已打烊 / 3 休息中
  businessHours: '10:00 - 22:00',
  address: '北京市朝阳区望京SOHO T1 一层 108',
  phone: '010-8888 6666',
  notice: '本店支持会员储值与积分抵现',
  tableNo: 'A03',
  sessionNo: 'S20261012001'
}

/* ==================== 首页区块（M07 / M08） ==================== */

export const homeBlocks = [
  {
    blockId: 1,
    type: 'BANNER',
    title: '',
    items: [
      { itemId: 11, title: '新客充 100 送 15', sub: '限首次充值', emoji: '🎁', bg: ['#FF8A4C', '#FF6B35'] },
      { itemId: 12, title: '会员日 全场 9 折', sub: '每周三', emoji: '👑', bg: ['#D4A96A', '#C8A063'] },
      { itemId: 13, title: '双人套餐立省 26', sub: '今日推荐', emoji: '🍲', bg: ['#FF6B6B', '#E85520'] }
    ]
  },
  {
    blockId: 2,
    type: 'COMBO',
    title: '今日推荐套餐',
    // ★ 用户要求：套餐可轮转，多个推荐套餐横向滑动
    items: [
      {
        itemId: 21, dishId: 9001, name: '双人畅享套餐', emoji: '🍲', bg: ['#FFE3D3', '#FFD0B8'],
        price: 8800, originPrice: 11400, tag: '省 26 元', desc: '水煮牛肉 + 蒜蓉时蔬 + 米饭×2 + 酸梅汤×2'
      },
      {
        itemId: 22, dishId: 9002, name: '三人聚餐套餐', emoji: '🥘', bg: ['#FFE8D6', '#FFD9BE'],
        price: 13800, originPrice: 17600, tag: '省 38 元', desc: '毛血旺 + 干锅花菜 + 蒜蓉时蔬 + 米饭×3'
      },
      {
        itemId: 23, dishId: 9003, name: '单人商务套餐', emoji: '🍱', bg: ['#F1E7FF', '#E4D6FF'],
        price: 4200, originPrice: 5200, tag: '省 10 元', desc: '宫保鸡丁 + 米饭 + 例汤'
      }
    ]
  },
  {
    blockId: 3,
    type: 'DISH',
    title: '招牌热销',
    items: [
      { itemId: 31, dishId: 1001, name: '水煮牛肉', emoji: '🥩', bg: ['#FFE1D6', '#FFCDB8'], price: 5800, vipPrice: 5200, monthSales: 328 },
      { itemId: 32, dishId: 1002, name: '毛血旺', emoji: '🌶️', bg: ['#FFDCD6', '#FFC4B8'], price: 6800, vipPrice: 6100, monthSales: 256 },
      { itemId: 33, dishId: 1003, name: '宫保鸡丁', emoji: '🍗', bg: ['#FFE8CC', '#FFD9A8'], price: 3800, vipPrice: 3400, monthSales: 412 }
    ]
  },
  {
    blockId: 4,
    type: 'DISH',
    title: '会员专享价',
    items: [
      { itemId: 41, dishId: 1004, name: '蒜蓉时蔬', emoji: '🥬', bg: ['#DFF5E1', '#C6EBCB'], price: 2800, vipPrice: 2200, monthSales: 189 },
      { itemId: 42, dishId: 1005, name: '酸梅汤', emoji: '🥤', bg: ['#E6E9FF', '#D2D8FF'], price: 1200, vipPrice: 900, monthSales: 520 }
    ]
  }
]

/* ==================== 菜单（M10） ==================== */

export const menu = {
  categories: [
    { categoryId: 101, name: '招牌热销', sort: 1 },
    { categoryId: 102, name: '经典川菜', sort: 2 },
    { categoryId: 103, name: '素菜汤品', sort: 3 },
    { categoryId: 104, name: '主食饮品', sort: 4 },
    { categoryId: 105, name: '超值套餐', sort: 5 }
  ],
  dishes: [
    {
      dishId: 1001, categoryId: 101, name: '水煮牛肉', emoji: '🥩', bg: ['#FFE1D6', '#FFCDB8'],
      desc: '牛里脊配秘制红油，麻辣鲜香，牛肉嫩滑',
      price: 5800, vipPrice: 5200, isCombo: 0, soldOut: false, monthSales: 328,
      skus: [
        { skuId: 2001, name: '标准份', deltaPrice: 0 },
        { skuId: 2002, name: '大份', deltaPrice: 1500 }
      ],
      /**
       * 规格组：辣度这种互斥的用单选，加料这种可叠加的用多选，
       * 而且都可以不选（required: false）—— 不该逼顾客必须选一个口味。
       */
      specGroups: [
        {
          groupId: 1, groupName: '辣度', required: false, multi: false,
          items: [
            { specId: 11, name: '微辣', deltaPrice: 0 },
            { specId: 12, name: '中辣', deltaPrice: 0 },
            { specId: 13, name: '重辣', deltaPrice: 0 }
          ]
        },
        {
          groupId: 2, groupName: '加料', required: false, multi: true,
          items: [
            { specId: 21, name: '加牛肉', deltaPrice: 800 },
            { specId: 22, name: '加宽粉', deltaPrice: 300 }
          ]
        }
      ]
    },
    {
      dishId: 1002, categoryId: 101, name: '毛血旺', emoji: '🌶️', bg: ['#FFDCD6', '#FFC4B8'],
      desc: '鸭血、毛肚、黄喉，麻辣浓汤一锅鲜',
      price: 6800, vipPrice: 6100, isCombo: 0, soldOut: false, monthSales: 256,
      skus: [{ skuId: 2003, name: '标准份', deltaPrice: 0 }],
      specGroups: [
        {
          groupId: 3, groupName: '辣度', required: false, multi: false,
          items: [
            { specId: 12, name: '中辣', deltaPrice: 0 },
            { specId: 13, name: '重辣', deltaPrice: 0 }
          ]
        }
      ]
    },
    {
      dishId: 1003, categoryId: 101, name: '宫保鸡丁', emoji: '🍗', bg: ['#FFE8CC', '#FFD9A8'],
      desc: '鸡腿肉配油酥花生，酸甜微辣',
      price: 3800, vipPrice: 3400, isCombo: 0, soldOut: false, monthSales: 412,
      skus: [{ skuId: 2004, name: '标准份', deltaPrice: 0 }],
      specGroups: []
    },
    {
      dishId: 1006, categoryId: 101, name: '干锅花菜', emoji: '🥦', bg: ['#E8F5E1', '#D8EBCD'],
      desc: '有机花菜配腊肉，干香入味',
      price: 4200, vipPrice: null, isCombo: 0, soldOut: false, monthSales: 167,
      skus: [{ skuId: 2005, name: '标准份', deltaPrice: 0 }],
      specGroups: []
    },
    {
      dishId: 1007, categoryId: 101, name: '凉拌黄瓜', emoji: '🥒', bg: ['#DFF5E1', '#C6EBCB'],
      desc: '脆爽解腻，蒜香十足',
      price: 3000, vipPrice: null, isCombo: 0, soldOut: false, monthSales: 143,
      skus: [{ skuId: 2006, name: '标准份', deltaPrice: 0 }],
      specGroups: []
    },
    {
      dishId: 1008, categoryId: 102, name: '夫妻肺片', emoji: '🍢', bg: ['#FFDCD6', '#FFC4B8'],
      desc: '牛杂凉拌，红油香辣',
      price: 4800, vipPrice: 4300, isCombo: 0, soldOut: true, monthSales: 98,
      skus: [{ skuId: 2007, name: '标准份', deltaPrice: 0 }],
      specGroups: []
    },
    {
      dishId: 1004, categoryId: 103, name: '蒜蓉时蔬', emoji: '🥬', bg: ['#DFF5E1', '#C6EBCB'],
      desc: '当日鲜蔬，蒜蓉清炒',
      price: 2800, vipPrice: 2200, isCombo: 0, soldOut: false, monthSales: 189,
      skus: [{ skuId: 2008, name: '标准份', deltaPrice: 0 }],
      specGroups: []
    },
    {
      dishId: 1009, categoryId: 103, name: '番茄蛋汤', emoji: '🍅', bg: ['#FFE1D6', '#FFCDB8'],
      desc: '番茄配蛋花，清爽解辣',
      price: 1800, vipPrice: 1600, isCombo: 0, soldOut: false, monthSales: 231,
      skus: [{ skuId: 2009, name: '标准份', deltaPrice: 0 }],
      specGroups: []
    },
    {
      dishId: 1010, categoryId: 104, name: '米饭', emoji: '🍚', bg: ['#F3EFE7', '#E8E1D5'],
      desc: '东北五常大米',
      price: 300, vipPrice: null, isCombo: 0, soldOut: false, monthSales: 1204,
      skus: [{ skuId: 2010, name: '碗', deltaPrice: 0 }],
      specGroups: []
    },
    {
      dishId: 1005, categoryId: 104, name: '酸梅汤', emoji: '🥤', bg: ['#E6E9FF', '#D2D8FF'],
      desc: '自熬酸梅汤，冰镇解辣',
      price: 1200, vipPrice: 900, isCombo: 0, soldOut: false, monthSales: 520,
      skus: [{ skuId: 2011, name: '杯', deltaPrice: 0 }],
      specGroups: []
    },
    /* ---------- 套餐：不叠加会员价、不可叠加券 ---------- */
    {
      dishId: 9001, categoryId: 105, name: '双人畅享套餐', emoji: '🍲', bg: ['#FFE3D3', '#FFD0B8'],
      desc: '水煮牛肉 + 蒜蓉时蔬 + 米饭×2 + 酸梅汤×2',
      price: 8800, vipPrice: null, isCombo: 1, soldOut: false, monthSales: 76,
      skus: [{ skuId: 3001, name: '双人份', deltaPrice: 0 }],
      specGroups: [],
      comboItems: [
        { dishId: 1001, name: '水煮牛肉', qty: 1 },
        { dishId: 1004, name: '蒜蓉时蔬', qty: 1 },
        { dishId: 1010, name: '米饭', qty: 2 },
        { dishId: 1005, name: '酸梅汤', qty: 2 }
      ]
    },
    {
      dishId: 9002, categoryId: 105, name: '三人聚餐套餐', emoji: '🥘', bg: ['#FFE8D6', '#FFD9BE'],
      desc: '毛血旺 + 干锅花菜 + 蒜蓉时蔬 + 米饭×3',
      price: 13800, vipPrice: null, isCombo: 1, soldOut: false, monthSales: 41,
      skus: [{ skuId: 3002, name: '三人份', deltaPrice: 0 }],
      specGroups: [],
      comboItems: [
        { dishId: 1002, name: '毛血旺', qty: 1 },
        { dishId: 1006, name: '干锅花菜', qty: 1 },
        { dishId: 1004, name: '蒜蓉时蔬', qty: 1 },
        { dishId: 1010, name: '米饭', qty: 3 }
      ]
    },
    {
      dishId: 9003, categoryId: 105, name: '单人商务套餐', emoji: '🍱', bg: ['#F1E7FF', '#E4D6FF'],
      desc: '宫保鸡丁 + 米饭 + 番茄蛋汤',
      price: 4200, vipPrice: null, isCombo: 1, soldOut: false, monthSales: 133,
      skus: [{ skuId: 3003, name: '单人份', deltaPrice: 0 }],
      specGroups: [],
      comboItems: [
        { dishId: 1003, name: '宫保鸡丁', qty: 1 },
        { dishId: 1010, name: '米饭', qty: 1 },
        { dishId: 1009, name: '番茄蛋汤', qty: 1 }
      ]
    }
  ]
}

/* ==================== 会员（M03 / M06） ==================== */

export const memberProfile = {
  memberId: 72001,
  nickname: '张小食',
  avatarText: '张',
  phone: '138****8888',
  levelId: 3,
  levelName: '黄金会员',
  levelIcon: '🥇',
  growth: 1250,
  nextLevelName: '铂金会员',
  nextLevelGrowth: 2000,
  // 储值：本金 / 赠送金 / 冻结 必须分开（退款时只退本金）
  stored: { principal: 30000, gift: 5000, frozen: 0 },
  point: 1600,
  couponCount: 3,
  paidCard: { cardName: '吃喝月卡', expireAt: '2026-11-30', discountPercent: 95 }
}

export const levelRules = [
  { levelId: 1, name: '普通会员', icon: '🥉', minGrowth: 0, rights: ['生日积分双倍'] },
  { levelId: 2, name: '白银会员', icon: '🥈', minGrowth: 500, rights: ['会员价', '生日积分双倍'] },
  { levelId: 3, name: '黄金会员', icon: '🥇', minGrowth: 1000, rights: ['会员价', '生日积分双倍', '每月赠 1 张券'] },
  { levelId: 4, name: '铂金会员', icon: '💎', minGrowth: 2000, rights: ['会员价', '生日积分双倍', '每月赠 2 张券', '优先排单'] }
]

/* ==================== 券包（M32） ==================== */

export const coupons = [
  {
    couponNo: 'C20261001001', name: '满 200 减 20', type: 1,
    threshold: 20000, discountAmount: 2000,
    startAt: '2026-10-01', endAt: '2026-10-31',
    expireAt: '2026-10-31T23:59:59+08:00', endDateText: '2026-10-31',
    excludeCombo: 1, usable: true, used: false, status: 1
  },
  {
    couponNo: 'C20261005002', name: '8 折券', type: 2,
    threshold: 0, discountPercent: 80,
    startAt: '2026-10-05', endAt: '2026-10-20',
    expireAt: '2026-10-20T23:59:59+08:00', endDateText: '2026-10-20',
    excludeCombo: 1, usable: true, used: false, status: 1
  },
  {
    couponNo: 'C20260920003', name: '新客立减 15', type: 1,
    threshold: 5000, discountAmount: 1500,
    startAt: '2026-09-20', endAt: '2026-09-30',
    expireAt: '2026-09-30T23:59:59+08:00', endDateText: '2026-09-30',
    excludeCombo: 0, usable: false, used: false, status: 3,
    disabledReason: '已过期'
  }
]

/* ==================== 储值（M23 / M24 / M28） ==================== */

export const storedPlans = [
  { planId: 1, amount: 10000, gift: 1500, label: '充 100 送 15', hot: false },
  { planId: 2, amount: 30000, gift: 4000, label: '充 300 送 40', hot: true },
  { planId: 3, amount: 50000, gift: 8000, label: '充 500 送 80', hot: false },
  { planId: 4, amount: 100000, gift: 20000, label: '充 1000 送 200', hot: false }
]

export const storedFlow = [
  { flowId: 1, type: 1, typeName: '充值', amount: 30000, balance: 35000, createdAt: '2026-10-05 18:22', remark: '充 300 送 40' },
  { flowId: 2, type: 2, typeName: '消费', amount: -8800, balance: 26200, createdAt: '2026-10-08 12:10', remark: '订单 O20261008121' },
  { flowId: 3, type: 2, typeName: '消费', amount: -3000, balance: 23200, createdAt: '2026-10-11 19:05', remark: '订单 O20261011907' },
  { flowId: 4, type: 1, typeName: '充值', amount: 11800, balance: 35000, createdAt: '2026-10-12 11:30', remark: '补缴本金' }
]

/* ==================== 积分（M29 / M30 / M31） ==================== */

export const pointAccount = {
  balance: 1600,
  totalEarned: 4200,
  totalUsed: 2600
}

/**
 * 积分规则（M31）—— 策略 A：储值支付部分不计积分
 */
export const pointRule = {
  baseType: 1,          // 1 = 只按实付现金部分计积分（2 = 按订单实付总额，储值同样累积）
  baseTypeName: '实付现金',
  pointValue: 1,        // 1 积分 = 1 分钱
  pointPerYuan: 1,      // 每 1 元得 1 积分（真实 PointRuleConfig 原生单位；yuanPerPoint 是其倒数）
  yuanPerPoint: 1,      // 每 1 元得 1 积分（= 1 / pointPerYuan，仅展示用）
  maxDeductPercent: 20, // 积分抵现不超过应付额的 20%
  desc: '每实付 1 元得 1 积分；储值本金、赠送金、积分抵现部分均不产生积分'
}

export const pointFlow = [
  { flowId: 1, type: 1, typeName: '消费获得', amount: 85, balance: 1685, createdAt: '2026-10-11 19:05', remark: '订单 O20261011907 实付 85 元' },
  { flowId: 2, type: 2, typeName: '抵现使用', amount: -1600, balance: 85, createdAt: '2026-10-10 13:41', remark: '订单 O20261010033' },
  { flowId: 3, type: 1, typeName: '消费获得', amount: 120, balance: 1685, createdAt: '2026-10-08 12:10', remark: '订单 O20261008121 实付 120 元' },
  { flowId: 4, type: 3, typeName: '人工调整', amount: 500, balance: 1565, createdAt: '2026-10-06 10:02', remark: '店长补偿' },
  { flowId: 5, type: 1, typeName: '消费获得', amount: 1065, balance: 1065, createdAt: '2026-10-01 18:44', remark: '历史累计' }
]

/* ==================== 成长值（对应 member_growth） ==================== */

export const growthFlow = [
  { flowId: 1, amount: 85, balance: 1250, createdAt: '2026-10-11 19:05', remark: '订单 O20261011907' },
  { flowId: 2, amount: 120, balance: 1165, createdAt: '2026-10-08 12:10', remark: '订单 O20261008121' },
  { flowId: 3, amount: -45, balance: 1045, createdAt: '2026-10-09 15:20', remark: '退款冲正 O20261008121' },
  { flowId: 4, amount: 1090, balance: 1090, createdAt: '2026-09-28 20:31', remark: '历史累计' }
]

/* ==================== 订单（M19 / M20） ==================== */

export const orders = [
  {
    orderNo: 'O20261011907',
    shopId: 1001,
    status: 4, // 1待支付 2已支付 3制作中 4已完成 5已取消 6退款中 7已退款
    statusName: '已完成',
    createdAt: '2026-10-11 19:02',
    paidAt: '2026-10-11T19:05:00',
    payAmount: 8500,
    originAmount: 11400,
    discountAmount: 2900,
    items: [
      { itemId: 'i1', dishId: 1001, dishName: '水煮牛肉', emoji: '🥩', bg: ['#FFE1D6', '#FFCDB8'], qty: 1, unitPrice: 5800, vipPrice: 5200, isCombo: 0, discountAmount: 600, payableAmount: 5200 },
      { itemId: 'i2', dishId: 1007, dishName: '凉拌黄瓜', emoji: '🥒', bg: ['#DFF5E1', '#C6EBCB'], qty: 1, unitPrice: 3000, vipPrice: null, isCombo: 0, discountAmount: 600, payableAmount: 2400 },
      { itemId: 'i3', dishId: 1010, dishName: '米饭', emoji: '🍚', bg: ['#F3EFE7', '#E8E1D5'], qty: 2, unitPrice: 300, vipPrice: null, isCombo: 0, discountAmount: 100, payableAmount: 500 }
    ],
    payments: [
      { channel: 2, payChannel: 2, channelName: '储值本金', amount: 2000, refundedAmount: 0, status: 1, paidAt: '2026-10-11T19:05:00' },
      { channel: 3, payChannel: 3, channelName: '储值赠送金', amount: 1500, refundedAmount: 0, status: 1, paidAt: '2026-10-11T19:05:00' },
      { channel: 1, payChannel: 1, channelName: '微信支付', amount: 5000, refundedAmount: 0, status: 1, paidAt: '2026-10-11T19:05:00' }
    ]
  },
  {
    orderNo: 'O20261008121',
    shopId: 1001,
    status: 7,
    statusName: '已退款',
    createdAt: '2026-10-08 12:08',
    paidAt: '2026-10-08T12:10:00',
    payAmount: 12000,
    originAmount: 13800,
    discountAmount: 1800,
    items: [
      { itemId: 'i1', dishId: 9001, dishName: '双人畅享套餐', emoji: '🍲', bg: ['#FFE3D3', '#FFD0B8'], qty: 1, unitPrice: 8800, vipPrice: null, isCombo: 1, discountAmount: 0, payableAmount: 8800 },
      { itemId: 'i2', dishId: 1005, dishName: '酸梅汤', emoji: '🥤', bg: ['#E6E9FF', '#D2D8FF'], qty: 2, unitPrice: 1200, vipPrice: 900, isCombo: 0, discountAmount: 600, payableAmount: 1800 }
    ],
    payments: [
      { channel: 1, payChannel: 1, channelName: '微信支付', amount: 12000, refundedAmount: 12000, status: 3, paidAt: '2026-10-08T12:10:00' }
    ]
  }
]
