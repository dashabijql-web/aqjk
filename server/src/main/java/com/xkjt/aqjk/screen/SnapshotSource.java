package com.xkjt.aqjk.screen;

import java.util.List;

/** 各库此刻的快照（包内私有：快照里是全部矿的数，只有本包能拿，给出去之前必须按账号的矿挑）。测试里换成假的。 */
interface SnapshotSource {

    /** 各库的快照，顺序同配置（xj、sg、tg）。 */
    List<DbSnapshot> snapshots();
}
