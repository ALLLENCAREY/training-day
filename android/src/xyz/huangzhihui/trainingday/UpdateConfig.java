package xyz.huangzhihui.trainingday;

/**
 * 更新源配置。两个发行版（开源 / 品牌）共用同一套 Updater 代码，只换这个文件。
 * 开源版：公开清单多源（Gitee → jsDelivr → GitHub raw → 代理），包里不写任何密钥。
 */
public final class UpdateConfig {

    /** true = 开源版（公开多源）；false = 品牌版（私有仓库 + token）。 */
    public static final boolean OSS = true;

    public static final String CHANNEL = "oss";

    /** 开源版不走仓库 API，这两个字段留空即可。 */
    public static final String REPO_OWNER = "ALLLENCAREY";
    public static final String REPO_NAME = "training-day";

    public static final String MANIFEST_PATH = "latest.json";

    /** 开源版没有 token。 */
    public static final String TOKEN = "";

    /**
     * 清单地址，按顺序尝试。
     * Gitee 放第一：国内直连最快；jsDelivr 第二（发版后脚本会 purge 缓存）；
     * GitHub raw 第三，gh-proxy 代理兜底第四。
     */
    public static final String[] OSS_MANIFESTS = new String[]{
            "https://gitee.com/ReDiveCarey/training-day/raw/main/latest.json",
            "https://fastly.jsdelivr.net/gh/ALLLENCAREY/training-day@main/latest.json",
            "https://raw.githubusercontent.com/ALLLENCAREY/training-day/main/latest.json",
            "https://gh-proxy.com/https://raw.githubusercontent.com/ALLLENCAREY/training-day/main/latest.json"
    };

    private UpdateConfig() {
    }
}
