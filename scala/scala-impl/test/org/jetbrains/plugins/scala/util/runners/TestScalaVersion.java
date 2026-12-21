package org.jetbrains.plugins.scala.util.runners;

import org.jetbrains.plugins.scala.LatestScalaVersions;

// required at compile time to use in annotations
public enum TestScalaVersion {

    Scala_2_10_0, Scala_2_10_6, Scala_2_10,
    Scala_2_11_0, Scala_2_11,
    Scala_2_12_0, Scala_2_12_6, Scala_2_12_12, Scala_2_12,
    Scala_2_13_0, Scala_2_13,
    Scala_3_0,
    Scala_3_1,
    Scala_3_2,
    Scala_3_3_0, Scala_3_3, Scala_3_3_10_RC1,
    Scala_3_4,
    Scala_3_5,
    Scala_3_6,
    Scala_3_7,
    Scala_3_8,
    Scala_3_9, Scala_3_9_1_RC1,
    Scala_3_10, Scala_3_10_1_RC1,
    Scala_3_Latest,
    Scala_3_Latest_RC,
    Scala_3_Next_RC,
    ;

    public org.jetbrains.plugins.scala.ScalaVersion toProductionVersion() {
        return switch (this) {
            case Scala_2_10 -> LatestScalaVersions.Scala_2_10();
            case Scala_2_11 -> LatestScalaVersions.Scala_2_11();
            case Scala_2_12 -> LatestScalaVersions.Scala_2_12();
            case Scala_2_12_6 -> LatestScalaVersions.Scala_2_12().withMinor(6);
            case Scala_2_12_12 -> LatestScalaVersions.Scala_2_12().withMinor(12);
            case Scala_2_13 -> LatestScalaVersions.Scala_2_13();
            case Scala_2_10_0 -> LatestScalaVersions.Scala_2_10().withMinor(0);
            case Scala_2_10_6 ->  LatestScalaVersions.Scala_2_10().withMinor(6);
            case Scala_2_11_0 -> LatestScalaVersions.Scala_2_11().withMinor(0);
            case Scala_2_12_0 -> LatestScalaVersions.Scala_2_12().withMinor(0);
            case Scala_2_13_0 -> LatestScalaVersions.Scala_2_13().withMinor(0);
            case Scala_3_0 -> LatestScalaVersions.Scala_3_0();
            case Scala_3_1 -> LatestScalaVersions.Scala_3_1();
            case Scala_3_2 -> LatestScalaVersions.Scala_3_2();
            case Scala_3_3 -> LatestScalaVersions.Scala_3_3();
            case Scala_3_3_10_RC1 -> LatestScalaVersions.Scala_3_3().withMinor("10-RC1");
            case Scala_3_3_0 -> LatestScalaVersions.Scala_3_0().withMinor(0);
            case Scala_3_4 -> LatestScalaVersions.Scala_3_4();
            case Scala_3_5 -> LatestScalaVersions.Scala_3_5();
            case Scala_3_6 -> LatestScalaVersions.Scala_3_6();
            case Scala_3_7 -> LatestScalaVersions.Scala_3_7();
            case Scala_3_8 -> LatestScalaVersions.Scala_3_8();
            case Scala_3_9 -> LatestScalaVersions.Scala_3_9();
            case Scala_3_9_1_RC1 -> LatestScalaVersions.Scala_3_9().withMinor("1-RC1");
            case Scala_3_10 -> LatestScalaVersions.Scala_3_10();
            case Scala_3_10_1_RC1 -> LatestScalaVersions.Scala_3_10().withMinor("1-RC1");
            case Scala_3_Latest -> LatestScalaVersions.Scala_3();
            case Scala_3_Latest_RC -> LatestScalaVersions.Scala_3_LTS_RC();
            case Scala_3_Next_RC -> LatestScalaVersions.Scala_3_Next_RC();
        };
    }
}
