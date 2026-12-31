package com.myhd2.hd2weapons.data;

/** MyHD2 POC. Keys are TaCZ data paths, not display or item IDs. */
public final class DefaultGunErgonomics {
    private DefaultGunErgonomics() {}

    public static int lookup(String namespace, String path) {
        if (!"tacz".equals(namespace)) return -1;
        return switch (path) {
            case "aa12_data" -> 31;
            case "ai_awp_data" -> 35;
            case "ak47_data" -> 55;
            case "aug_data" -> 68;
            case "b93r_data" -> 86;
            case "cz75_data" -> 89;
            case "db_long_data" -> 52;
            case "db_short_data" -> 84;
            case "deagle_data" -> 60;
            case "deagle_golden_data" -> 64;
            case "fn_evolys_data" -> 39;
            case "fn_fal_data" -> 49;
            case "g36k_data" -> 73;
            case "glock_17_data" -> 96;
            case "hk_g3_data" -> 42;
            case "hk_mk23_data" -> 74;
            case "hk_mp5a5_data" -> 85;
            case "hk416d_data" -> 67;
            case "kar98_data" -> 48;
            case "lonetrail_data" -> 44;
            case "m1014_data" -> 58;
            case "m107_data" -> 21;
            case "m16a1_data" -> 69;
            case "m16a4_data" -> 61;
            case "m1911_data" -> 91;
            case "m249_data" -> 28;
            case "m320_data" -> 56;
            case "m4a1_data" -> 71;
            case "m700_data" -> 51;
            case "m870_data" -> 62;
            case "m95_data" -> 16;
            case "m9a4_data" -> 93;
            case "minigun_data" -> 5;
            case "mk14_data" -> 46;
            case "p320_data" -> 94;
            case "p90_data" -> 82;
            case "qbz_191_data" -> 65;
            case "qbz_95_data" -> 70;
            case "rhino357_data" -> 72;
            case "rpg7_data" -> 22;
            case "rpk_data" -> 45;
            case "scar_h_data" -> 47;
            case "scar_l_data" -> 63;
            case "sks_tactical_data" -> 57;
            case "spas_12_data" -> 43;
            case "spr15hb_data" -> 54;
            case "springfield1873_data" -> 41;
            case "taurus500_data" -> 49;
            case "taurus943_data" -> 81;
            case "timeless50_data" -> 58;
            case "type_81_data" -> 59;
            case "ump45_data" -> 79;
            case "uzi_data" -> 90;
            case "vector45_data" -> 76;
            default -> -1;
        };
    }
}
