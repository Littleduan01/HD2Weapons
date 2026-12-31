package com.myhd2.hd2weapons.data;

/** POC reserve limits, excluding the loaded magazine. No changes to vendor pack files. */
public final class MagazinePolicy {
    private MagazinePolicy(){}
    public static int start(int limit){return (limit+1)/2;}
    public static int standard(String path){
        return switch(path){
            case "fn_evolys","m249","m107","m95" -> 3;
            case "aa12","ai_awp","m700","rpk","deagle_golden","p90" -> 4;
            case "deagle","timeless50","fn_fal","hk_g3","mk14","scar_h","sks_tactical","spr15hb" -> 5;
            case "ak47","aug","g36k","hk416d","m16a1","m16a4","m4a1","qbz_191","qbz_95",
                    "scar_l","type_81","vector45","b93r","hk_mk23" -> 6;
            case "hk_mp5a5","ump45","uzi","glock_17","m9a4","cz75","p320","m1911" -> 7;
            default -> 0; // Tubes, revolvers, break/single shots, internal and inventory feeds.
        };
    }
    /** Existing MAGAZINE_ITEM packs also use that item for specialist reloads.
     * Keep their Lua reload sequence and feed unchanged. */
    public static int reserve(String namespace,String path){
        if("tacz".equals(namespace))return standard(path);
        if(!"zeta".equals(namespace))return 0;
        return switch(path){
            case "arc12","cqc30","quasar","test_railgun" -> 0;
            case "mgx42","m105","m206","m1000","flam66","las98","ultimatum","eat411" -> 3;
            case "ac7","apw1","crossbow","gl21","plas45","plas101","sg451","gr8","rl77","las13","las58" -> 4;
            case "ar32","br_14","plas_1","sg225sp","r6","gp31","las_16","las_5","p4" -> 5;
            case "ar21","ar61","mp98","p113","p92","railgun","sg20","sg8","sg8p","sg8s","sg97","vg70" -> 6;
            case "ar2","smg32","dbs2","s11" -> 7;
            default -> 0;
        };
    }
}
