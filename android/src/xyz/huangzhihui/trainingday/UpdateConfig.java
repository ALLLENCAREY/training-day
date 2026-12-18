package xyz.huangzhihui.trainingday;

/**
 * 更新源配置。两个发行版（开源 / 品牌）共用同一套 Updater 代码，只换这个文件。
 * 开源版：公开清单多源（jsDelivr → GitHub raw → 代理），包里不写任何密钥。
 */
public final class UpdateConfig {

    /** true = 开源版（公开多源）；false = 品牌版（私有仓库 + token）。 */
    public static final boolean OSS = true;

    public static final String CHANNEL = "oss";

    /** 开源版不走仓库 API，这两个字段留空即可。 */
    public static final String REPO_OWNER = "ReDiveCarey";
    public static final String REPO_NAME = "training-day";

    public static final String MANIFEST_PATH = "latest.json";

    /** 开源版没有 token。 */
    public static final String TOKEN = "";

    /**
     * 清单地址，按顺序尝试。
     * jsDelivr 放第一：国内通常可达，发版后脚本会主动 purge 缓存。
     * 直连 GitHub raw 排第二，代理兜底第三。
     */
    public static final String[] OSS_MANIFESTS = new String[]{
            "https://fastly.jsdelivr.net/gh/ReDiveCarey/training-day@main/latest.json",
            "https://raw.githubusercontent.com/ReDiveCarey/training-day/main/latest.json",
            "https://gh-proxy.com/https://raw.githubusercontent.com/ReDiveCarey/training-day/main/latest.json"
    };

    private UpdateConfig() {
    }
}
