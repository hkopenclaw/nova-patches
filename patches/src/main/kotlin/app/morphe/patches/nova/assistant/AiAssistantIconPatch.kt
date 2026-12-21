package app.morphe.patches.nova.assistant

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.removeInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.string
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import app.morphe.patches.nova.shared.Constants.COMPATIBILITY_NOVA
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter

// Nova Launcher 8.1.6 桌面搜尋列「助理」圖示改做 8 個 AI 入口：
// ChatGPT、Claude、Copilot、Gemini、Grok、Home Assistant、Muse、
// Perplexity。刪走 Google Assistant 嗰行，撳圖示開返揀咗嗰個 app。
//
// 背景（8.1.6 靜態核實，2026-12-21；同 8.1.1 架構一樣，
// 混淆名唔同）：
// - 圖示 enum Lzg/k; 得 GOOGLE_ASSISTANT(0)、GOOGLE_GEMINI(1)，
//   Gemini 無 static field，只喺 values() 陣列 Lzg/k;->s。
// - 偏好 searchbar_assist_icon（Lzg/j2; field t，getter k1()），
//   預設 GOOGLE_ASSISTANT，以 enum name 字串存 SharedPreferences，
//   讀取 Enum.valueOf 無 fallback——真刪 enum 值會令舊設定／
//   還原備份 crash。所以唔刪值：砌清單時濾走 ordinal 0，
//   預設改 Gemini，舊值 GOOGLE_ASSISTANT 一律當 Gemini 處理
//   （圖示、標籤、執行三處都映射過去）。
// - 設定清單 Lqk/a;->n 由 values() 砌；每行 Lzg/k;->b 按 ordinal
//   分派，Lzg/k;->g(iconRes, stringRes, composer, flags) 畫行；
//   其他 ordinal 原本空白。
// - 搜尋列圖示 Lfh/l;->a 按偏好 ordinal 俾 resource Uri，
//   其他 ordinal throw；設定預覽 Lzg/j2;->n 同樣 throw。
// - 執行 Lkm/l;->r0(Context) 唔讀偏好：系統助理係 Google app
//   GsaVoiceInteractionService 就發 VOICE_COMMAND（Google 已拆
//   處理，無反應），否則 SearchManager.launchAssist。
// - Manifest 有 QUERY_ALL_PACKAGES，查包名／launch intent 唔受
//   可見性限制。
//
// 做法：
// 1. Enum 加 7 個值（ordinal 2-8）：CHATGPT、CLAUDE、COPILOT、
//    GROK、HOME_ASSISTANT、MUSE、PERPLEXITY。清單、偏好儲存
//    （存名）自動支援。
// 2. 清單濾走 ordinal 0 並按用戶次序排：ChatGPT、Claude、
//    Copilot、Gemini、Grok、Home Assistant、Muse、Perplexity。
// 3. 預設值改 Gemini（values()[1]）。
// 4. 設定行：新 ordinal 用 sentinel（iconRes=stringRes=ordinal）
//    入 g()，g() 入面 painter 同標籤改經 helper：標籤寫死，
//    圖示用 PackageManager 拎目標 app 自己 icon（DrawablePainter
//    Lu9/a;）；app 未裝用通用助理圖示 ic_qsb_assistant_generic
//    (2131231490)。Ordinal 0 行映射 Gemini 圖示＋標籤。
// 5. 搜尋列圖示：新 ordinal 用目標 app icon resource Uri
//    （android.resource://<包名>/<iconId>，經 NovaApplication.y
//    static context 查 PackageManager）；未裝用通用圖示。
//    設定預覽 n() 只回 Nova resource id，動態唔到，新 ordinal
//    用通用圖示，ordinal 0 用 Gemini 圖示（已知限制）。
// 6. 執行 r0() 開頭分流去 helper：按偏好 ordinal 開對應 app
//    （getLaunchIntentForPackage＋NEW_TASK）；Copilot 先試
//    com.microsoft.copilot，唔得再試合併版
//    com.microsoft.office.officehubrow；未裝開 Play Store 頁
//    （market://，唔得再 https），全部失敗就無反應唔 crash。
//    Gemini（連舊值 Assistant）直接開 Gemini app，唔行系統
//    launchAssist：八個入口行為一致、唔受系統助理設定影響；
//    代價係入全屏 app，唔係助理 overlay。
//
// Fingerprint 用 class+name+descriptor（8.1.6 混淆名，版本鎖定），
// enum clinit 加唯一 const-string GOOGLE_GEMINI。

private object EnumClinitFingerprint : Fingerprint(
    definingClass = "Lzg/k;",
    name = "<clinit>",
    returnType = "V",
    parameters = listOf(),
    filters = listOf(string("GOOGLE_GEMINI"))
)

private object SettingsListFingerprint : Fingerprint(
    definingClass = "Lqk/a;",
    name = "n",
    returnType = "V",
    parameters = listOf("Lz0/v0;", "Lnk/a;", "Lz0/n;", "I")
)

private object PrefsClinitFingerprint : Fingerprint(
    definingClass = "Lzg/j2;",
    name = "<clinit>",
    returnType = "V",
    parameters = listOf(),
    filters = listOf(string("searchbar_assist_icon"))
)

private object RowDispatchFingerprint : Fingerprint(
    definingClass = "Lzg/k;",
    name = "b",
    returnType = "V",
    parameters = listOf("I", "Lz0/n;")
)

private object RowRenderFingerprint : Fingerprint(
    definingClass = "Lzg/k;",
    name = "g",
    returnType = "V",
    parameters = listOf("I", "I", "Lz0/n;", "I")
)

private object PreviewIconFingerprint : Fingerprint(
    definingClass = "Lzg/j2;",
    name = "n",
    returnType = "I",
    parameters = listOf()
)

private object SearchBarIconFingerprint : Fingerprint(
    definingClass = "Lfh/l;",
    name = "a",
    returnType = "Landroid/net/Uri;",
    parameters = listOf("Lfh/u;")
)

private object LaunchAssistantFingerprint : Fingerprint(
    definingClass = "Lkm/l;",
    name = "r0",
    returnType = "V",
    parameters = listOf("Landroid/content/Context;"),
    filters = listOf(string("launchAssist"))
)

@Suppress("unused")
val aiAssistantIconPatch = bytecodePatch(
    name = "AI assistant search bar icon",
    description = "Replace the Google Assistant search bar icon option with " +
        "ChatGPT, Claude, Copilot, Gemini, Grok, Home Assistant, Muse " +
        "and Perplexity, launching the selected app.",
    default = true
) {
    compatibleWith(COMPATIBILITY_NOVA)

    execute {
        // ---- Helpers 加落 enum class Lzg/k; ----
        mutableClassDefBy("Lzg/k;").apply {
            // ordinal -> 包名（0/1 Gemini，4 Copilot 主包名）
            methods.add(
                ImmutableMethod(
                    "Lzg/k;",
                    "morphePackage",
                    listOf(ImmutableMethodParameter("I", null, null)),
                    "Ljava/lang/String;",
                    AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
                    null,
                    null,
                    MutableMethodImplementation(3)
                ).toMutable().apply {
                    addInstructionsWithLabels(
                        0,
                        """
                            const/4 v0, 0x2
                            if-ne p0, v0, :morphe_not_chatgpt
                            const-string v0, "com.openai.chatgpt"
                            return-object v0
                            :morphe_not_chatgpt
                            nop
                            const/4 v0, 0x3
                            if-ne p0, v0, :morphe_not_claude
                            const-string v0, "com.anthropic.claude"
                            return-object v0
                            :morphe_not_claude
                            nop
                            const/4 v0, 0x4
                            if-ne p0, v0, :morphe_not_copilot
                            const-string v0, "com.microsoft.copilot"
                            return-object v0
                            :morphe_not_copilot
                            nop
                            const/4 v0, 0x5
                            if-ne p0, v0, :morphe_not_grok
                            const-string v0, "ai.x.grok"
                            return-object v0
                            :morphe_not_grok
                            nop
                            const/4 v0, 0x6
                            if-ne p0, v0, :morphe_not_ha
                            const-string v0, "io.homeassistant.companion.android"
                            return-object v0
                            :morphe_not_ha
                            nop
                            const/4 v0, 0x7
                            if-ne p0, v0, :morphe_not_muse
                            const-string v0, "com.facebook.aura"
                            return-object v0
                            :morphe_not_muse
                            nop
                            const/16 v0, 0x8
                            if-ne p0, v0, :morphe_default_gemini
                            const-string v0, "ai.perplexity.app.android"
                            return-object v0
                            :morphe_default_gemini
                            nop
                            const-string v0, "com.google.android.apps.bard"
                            return-object v0
                        """.trimIndent()
                    )
                }
            )

            // 設定行標籤：sentinel ordinal（<1000）寫死，否則原 string resource
            methods.add(
                ImmutableMethod(
                    "Lzg/k;",
                    "morpheLabel",
                    listOf(ImmutableMethodParameter("I", null, null), ImmutableMethodParameter("Lz0/n;", null, null)),
                    "Ljava/lang/String;",
                    AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
                    null,
                    null,
                    MutableMethodImplementation(3)
                ).toMutable().apply {
                    addInstructionsWithLabels(
                        0,
                        """
                            const/16 v0, 0x3e8
                            if-lt p0, v0, :morphe_sentinel
                            invoke-static {p0, p1}, Lta/a;->T(I Lz0/n;)Ljava/lang/String;
                            move-result-object v0
                            return-object v0
                            :morphe_sentinel
                            nop
                            const/4 v0, 0x2
                            if-ne p0, v0, :morphe_not_chatgpt
                            const-string v0, "ChatGPT"
                            return-object v0
                            :morphe_not_chatgpt
                            nop
                            const/4 v0, 0x3
                            if-ne p0, v0, :morphe_not_claude
                            const-string v0, "Claude"
                            return-object v0
                            :morphe_not_claude
                            nop
                            const/4 v0, 0x4
                            if-ne p0, v0, :morphe_not_copilot
                            const-string v0, "Copilot"
                            return-object v0
                            :morphe_not_copilot
                            nop
                            const/4 v0, 0x5
                            if-ne p0, v0, :morphe_not_grok
                            const-string v0, "Grok"
                            return-object v0
                            :morphe_not_grok
                            nop
                            const/4 v0, 0x6
                            if-ne p0, v0, :morphe_not_ha
                            const-string v0, "Home Assistant"
                            return-object v0
                            :morphe_not_ha
                            nop
                            const/4 v0, 0x7
                            if-ne p0, v0, :morphe_not_muse
                            const-string v0, "Muse"
                            return-object v0
                            :morphe_not_muse
                            nop
                            const/16 v0, 0x8
                            if-ne p0, v0, :morphe_default_gemini
                            const-string v0, "Perplexity"
                            return-object v0
                            :morphe_default_gemini
                            nop
                            const-string v0, "Gemini"
                            return-object v0
                        """.trimIndent()
                    )
                }
            )

            // 設定行圖示 painter：sentinel ordinal 拎目標 app icon
            methods.add(
                ImmutableMethod(
                    "Lzg/k;",
                    "morphePainter",
                    listOf(ImmutableMethodParameter("I", null, null), ImmutableMethodParameter("Lz0/n;", null, null), ImmutableMethodParameter("I", null, null)),
                    "Lx1/c;",
                    AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
                    null,
                    null,
                    MutableMethodImplementation(7)
                ).toMutable().apply {
                    addInstructionsWithLabels(
                        0,
                        """
                            const/16 v0, 0x3e8
                            if-lt p0, v0, :morphe_sentinel
                            invoke-static {p0, p1, p2}, Lkm/l;->f0(I Lz0/n; I)Lx1/c;
                            move-result-object v0
                            return-object v0
                            :morphe_sentinel
                            nop
                            sget-object v0, Lcom/teslacoilsw/launcher/NovaApplication;->y:Lcom/teslacoilsw/launcher/NovaApplication;
                            if-eqz v0, :morphe_generic
                            invoke-virtual {v0}, Landroid/content/Context;->getPackageManager()Landroid/content/pm/PackageManager;
                            move-result-object v0
                            invoke-static {p0}, Lzg/k;->morphePackage(I)Ljava/lang/String;
                            move-result-object v1
                            :morphe_try_icon
                            invoke-virtual {v0, v1}, Landroid/content/pm/PackageManager;->getApplicationIcon(Ljava/lang/String;)Landroid/graphics/drawable/Drawable;
                            move-result-object v2
                            new-instance v3, Lu9/a;
                            invoke-direct {v3, v2}, Lu9/a;-><init>(Landroid/graphics/drawable/Drawable;)V
                            return-object v3
                            :morphe_try_icon_end
                            nop
                            :morphe_icon_catch
                            move-exception v2
                            const/4 v2, 0x4
                            if-ne p0, v2, :morphe_generic
                            const-string v1, "com.microsoft.office.officehubrow"
                            :morphe_try_icon2
                            invoke-virtual {v0, v1}, Landroid/content/pm/PackageManager;->getApplicationIcon(Ljava/lang/String;)Landroid/graphics/drawable/Drawable;
                            move-result-object v2
                            new-instance v3, Lu9/a;
                            invoke-direct {v3, v2}, Lu9/a;-><init>(Landroid/graphics/drawable/Drawable;)V
                            return-object v3
                            :morphe_try_icon2_end
                            nop
                            :morphe_generic
                            nop
                            const v0, 2131231490
                            invoke-static {v0, p1, p2}, Lkm/l;->f0(I Lz0/n; I)Lx1/c;
                            move-result-object v0
                            return-object v0
                            .catch Ljava/lang/Exception; {:morphe_try_icon .. :morphe_try_icon_end} :morphe_icon_catch
                            .catch Ljava/lang/Exception; {:morphe_try_icon2 .. :morphe_try_icon2_end} :morphe_generic
                        """.trimIndent()
                    )
                }
            )

            // 搜尋列圖示 Uri：目標 app icon resource，未裝用通用圖示
            methods.add(
                ImmutableMethod(
                    "Lzg/k;",
                    "morpheIconUri",
                    listOf(ImmutableMethodParameter("I", null, null)),
                    "Landroid/net/Uri;",
                    AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
                    null,
                    null,
                    MutableMethodImplementation(6)
                ).toMutable().apply {
                    addInstructionsWithLabels(
                        0,
                        """
                            const/4 v0, 0x1
                            if-gt p0, v0, :morphe_dynamic
                            const v0, 2131231502
                            const/4 v1, 0x0
                            invoke-static {v0, v1}, Lfh/k;->a(I Z)Landroid/net/Uri;
                            move-result-object v0
                            return-object v0
                            :morphe_dynamic
                            nop
                            sget-object v0, Lcom/teslacoilsw/launcher/NovaApplication;->y:Lcom/teslacoilsw/launcher/NovaApplication;
                            if-eqz v0, :morphe_generic
                            invoke-virtual {v0}, Landroid/content/Context;->getPackageManager()Landroid/content/pm/PackageManager;
                            move-result-object v0
                            invoke-static {p0}, Lzg/k;->morphePackage(I)Ljava/lang/String;
                            move-result-object v1
                            :morphe_try_info
                            const/4 v2, 0x0
                            invoke-virtual {v0, v1, v2}, Landroid/content/pm/PackageManager;->getApplicationInfo(Ljava/lang/String; I)Landroid/content/pm/ApplicationInfo;
                            move-result-object v2
                            iget v2, v2, Landroid/content/pm/ApplicationInfo;->icon:I
                            if-lez v2, :morphe_generic
                            new-instance v3, Landroid/net/Uri${'$'}Builder;
                            invoke-direct {v3}, Landroid/net/Uri${'$'}Builder;-><init>()V
                            const-string v4, "android.resource"
                            invoke-virtual {v3, v4}, Landroid/net/Uri${'$'}Builder;->scheme(Ljava/lang/String;)Landroid/net/Uri${'$'}Builder;
                            move-result-object v3
                            invoke-virtual {v3, v1}, Landroid/net/Uri${'$'}Builder;->authority(Ljava/lang/String;)Landroid/net/Uri${'$'}Builder;
                            move-result-object v3
                            invoke-static {v2}, Ljava/lang/String;->valueOf(I)Ljava/lang/String;
                            move-result-object v2
                            invoke-virtual {v3, v2}, Landroid/net/Uri${'$'}Builder;->appendPath(Ljava/lang/String;)Landroid/net/Uri${'$'}Builder;
                            move-result-object v3
                            invoke-virtual {v3}, Landroid/net/Uri${'$'}Builder;->build()Landroid/net/Uri;
                            move-result-object v3
                            return-object v3
                            :morphe_try_info_end
                            nop
                            :morphe_info_catch
                            move-exception v2
                            const/4 v2, 0x4
                            if-ne p0, v2, :morphe_generic
                            const-string v1, "com.microsoft.office.officehubrow"
                            goto :morphe_try_info2
                            :morphe_try_info2
                            nop
                            const/4 v2, 0x0
                            invoke-virtual {v0, v1, v2}, Landroid/content/pm/PackageManager;->getApplicationInfo(Ljava/lang/String; I)Landroid/content/pm/ApplicationInfo;
                            move-result-object v2
                            iget v2, v2, Landroid/content/pm/ApplicationInfo;->icon:I
                            if-lez v2, :morphe_generic
                            new-instance v3, Landroid/net/Uri${'$'}Builder;
                            invoke-direct {v3}, Landroid/net/Uri${'$'}Builder;-><init>()V
                            const-string v4, "android.resource"
                            invoke-virtual {v3, v4}, Landroid/net/Uri${'$'}Builder;->scheme(Ljava/lang/String;)Landroid/net/Uri${'$'}Builder;
                            move-result-object v3
                            invoke-virtual {v3, v1}, Landroid/net/Uri${'$'}Builder;->authority(Ljava/lang/String;)Landroid/net/Uri${'$'}Builder;
                            move-result-object v3
                            invoke-static {v2}, Ljava/lang/String;->valueOf(I)Ljava/lang/String;
                            move-result-object v2
                            invoke-virtual {v3, v2}, Landroid/net/Uri${'$'}Builder;->appendPath(Ljava/lang/String;)Landroid/net/Uri${'$'}Builder;
                            move-result-object v3
                            invoke-virtual {v3}, Landroid/net/Uri${'$'}Builder;->build()Landroid/net/Uri;
                            move-result-object v3
                            return-object v3
                            :morphe_try_info2_end
                            nop
                            :morphe_generic
                            nop
                            const v0, 2131231490
                            const/4 v1, 0x0
                            invoke-static {v0, v1}, Lfh/k;->a(I Z)Landroid/net/Uri;
                            move-result-object v0
                            return-object v0
                            .catch Ljava/lang/Exception; {:morphe_try_info .. :morphe_try_info_end} :morphe_info_catch
                            .catch Ljava/lang/Exception; {:morphe_try_info2 .. :morphe_try_info2_end} :morphe_generic
                        """.trimIndent()
                    )
                }
            )

            // 設定清單：濾走 ordinal 0，按用戶次序排 8 個
            methods.add(
                ImmutableMethod(
                    "Lzg/k;",
                    "morpheFilterList",
                    listOf(ImmutableMethodParameter("Ljava/util/List;", null, null)),
                    "Ljava/util/List;",
                    AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
                    null,
                    null,
                    MutableMethodImplementation(4)
                ).toMutable().apply {
                    addInstructions(
                        0,
                        """
                            new-instance v0, Ljava/util/ArrayList;
                            invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
                            const/4 v1, 0x2
                            invoke-interface {p0, v1}, Ljava/util/List;->get(I)Ljava/lang/Object;
                            move-result-object v2
                            invoke-virtual {v0, v2}, Ljava/util/ArrayList;->add(Ljava/lang/Object;)Z
                            const/4 v1, 0x3
                            invoke-interface {p0, v1}, Ljava/util/List;->get(I)Ljava/lang/Object;
                            move-result-object v2
                            invoke-virtual {v0, v2}, Ljava/util/ArrayList;->add(Ljava/lang/Object;)Z
                            const/4 v1, 0x4
                            invoke-interface {p0, v1}, Ljava/util/List;->get(I)Ljava/lang/Object;
                            move-result-object v2
                            invoke-virtual {v0, v2}, Ljava/util/ArrayList;->add(Ljava/lang/Object;)Z
                            const/4 v1, 0x1
                            invoke-interface {p0, v1}, Ljava/util/List;->get(I)Ljava/lang/Object;
                            move-result-object v2
                            invoke-virtual {v0, v2}, Ljava/util/ArrayList;->add(Ljava/lang/Object;)Z
                            const/4 v1, 0x5
                            invoke-interface {p0, v1}, Ljava/util/List;->get(I)Ljava/lang/Object;
                            move-result-object v2
                            invoke-virtual {v0, v2}, Ljava/util/ArrayList;->add(Ljava/lang/Object;)Z
                            const/4 v1, 0x6
                            invoke-interface {p0, v1}, Ljava/util/List;->get(I)Ljava/lang/Object;
                            move-result-object v2
                            invoke-virtual {v0, v2}, Ljava/util/ArrayList;->add(Ljava/lang/Object;)Z
                            const/4 v1, 0x7
                            invoke-interface {p0, v1}, Ljava/util/List;->get(I)Ljava/lang/Object;
                            move-result-object v2
                            invoke-virtual {v0, v2}, Ljava/util/ArrayList;->add(Ljava/lang/Object;)Z
                            const/16 v1, 0x8
                            invoke-interface {p0, v1}, Ljava/util/List;->get(I)Ljava/lang/Object;
                            move-result-object v2
                            invoke-virtual {v0, v2}, Ljava/util/ArrayList;->add(Ljava/lang/Object;)Z
                            return-object v0
                        """.trimIndent()
                    )
                }
            )

            // 執行：開揀咗嗰個 app，未裝開 Play Store 頁
            methods.add(
                ImmutableMethod(
                    "Lzg/k;",
                    "morpheLaunch",
                    listOf(ImmutableMethodParameter("Landroid/content/Context;", null, null)),
                    "V",
                    AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
                    null,
                    null,
                    MutableMethodImplementation(7)
                ).toMutable().apply {
                    addInstructionsWithLabels(
                        0,
                        """
                            invoke-static {}, Lzg/j2;->k1()Lzg/d2;
                            move-result-object v0
                            invoke-virtual {v0}, Lzg/d2;->m()Ljava/lang/Object;
                            move-result-object v0
                            check-cast v0, Lzg/k;
                            invoke-virtual {v0}, Ljava/lang/Enum;->ordinal()I
                            move-result v0
                            invoke-static {v0}, Lzg/k;->morphePackage(I)Ljava/lang/String;
                            move-result-object v1
                            invoke-virtual {p0}, Landroid/content/Context;->getPackageManager()Landroid/content/pm/PackageManager;
                            move-result-object v2
                            invoke-virtual {v2, v1}, Landroid/content/pm/PackageManager;->getLaunchIntentForPackage(Ljava/lang/String;)Landroid/content/Intent;
                            move-result-object v3
                            if-nez v3, :morphe_launch
                            const/4 v4, 0x4
                            if-ne v0, v4, :morphe_store
                            const-string v1, "com.microsoft.office.officehubrow"
                            invoke-virtual {v2, v1}, Landroid/content/pm/PackageManager;->getLaunchIntentForPackage(Ljava/lang/String;)Landroid/content/Intent;
                            move-result-object v3
                            if-nez v3, :morphe_launch
                            const-string v1, "com.microsoft.copilot"
                            :morphe_store
                            nop
                            new-instance v3, Landroid/content/Intent;
                            const-string v4, "android.intent.action.VIEW"
                            invoke-direct {v3, v4}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V
                            new-instance v4, Ljava/lang/StringBuilder;
                            invoke-direct {v4}, Ljava/lang/StringBuilder;-><init>()V
                            const-string v5, "market://details?id="
                            invoke-virtual {v4, v5}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                            move-result-object v4
                            invoke-virtual {v4, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                            move-result-object v4
                            invoke-virtual {v4}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                            move-result-object v4
                            invoke-static {v4}, Landroid/net/Uri;->parse(Ljava/lang/String;)Landroid/net/Uri;
                            move-result-object v4
                            invoke-virtual {v3, v4}, Landroid/content/Intent;->setData(Landroid/net/Uri;)Landroid/content/Intent;
                            :morphe_launch
                            nop
                            const/high16 v4, 0x10000000
                            invoke-virtual {v3, v4}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;
                            :morphe_try_start
                            invoke-virtual {p0, v3}, Landroid/content/Context;->startActivity(Landroid/content/Intent;)V
                            return-void
                            :morphe_try_start_end
                            nop
                            :morphe_start_catch
                            move-exception v4
                            new-instance v3, Landroid/content/Intent;
                            const-string v4, "android.intent.action.VIEW"
                            invoke-direct {v3, v4}, Landroid/content/Intent;-><init>(Ljava/lang/String;)V
                            new-instance v4, Ljava/lang/StringBuilder;
                            invoke-direct {v4}, Ljava/lang/StringBuilder;-><init>()V
                            const-string v5, "https://play.google.com/store/apps/details?id="
                            invoke-virtual {v4, v5}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                            move-result-object v4
                            invoke-virtual {v4, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                            move-result-object v4
                            invoke-virtual {v4}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                            move-result-object v4
                            invoke-static {v4}, Landroid/net/Uri;->parse(Ljava/lang/String;)Landroid/net/Uri;
                            move-result-object v4
                            invoke-virtual {v3, v4}, Landroid/content/Intent;->setData(Landroid/net/Uri;)Landroid/content/Intent;
                            const/high16 v4, 0x10000000
                            invoke-virtual {v3, v4}, Landroid/content/Intent;->addFlags(I)Landroid/content/Intent;
                            :morphe_try_start2
                            invoke-virtual {p0, v3}, Landroid/content/Context;->startActivity(Landroid/content/Intent;)V
                            return-void
                            :morphe_try_start2_end
                            nop
                            :morphe_done
                            nop
                            return-void
                            .catch Ljava/lang/Exception; {:morphe_try_start .. :morphe_try_start_end} :morphe_start_catch
                            .catch Ljava/lang/Exception; {:morphe_try_start2 .. :morphe_try_start2_end} :morphe_done
                        """.trimIndent()
                    )
                }
            )
        }

        // ---- 1. Enum 加 7 個值 ----
        EnumClinitFingerprint.method.apply {
            // 原本 [9] filled-new-array、[10] move-result、[11] sput values
            removeInstructions(9, 3)
            addInstructions(
                9,
                """
                    const/16 v2, 0x9
                    new-array v2, v2, [Lzg/k;
                    const/4 v3, 0x0
                    aput-object v0, v2, v3
                    const/4 v3, 0x1
                    aput-object v1, v2, v3
                    new-instance v0, Lzg/k;
                    const-string v1, "CHATGPT"
                    const/4 v3, 0x2
                    invoke-direct {v0, v1, v3}, Ljava/lang/Enum;-><init>(Ljava/lang/String; I)V
                    aput-object v0, v2, v3
                    new-instance v0, Lzg/k;
                    const-string v1, "CLAUDE"
                    const/4 v3, 0x3
                    invoke-direct {v0, v1, v3}, Ljava/lang/Enum;-><init>(Ljava/lang/String; I)V
                    aput-object v0, v2, v3
                    new-instance v0, Lzg/k;
                    const-string v1, "COPILOT"
                    const/4 v3, 0x4
                    invoke-direct {v0, v1, v3}, Ljava/lang/Enum;-><init>(Ljava/lang/String; I)V
                    aput-object v0, v2, v3
                    new-instance v0, Lzg/k;
                    const-string v1, "GROK"
                    const/4 v3, 0x5
                    invoke-direct {v0, v1, v3}, Ljava/lang/Enum;-><init>(Ljava/lang/String; I)V
                    aput-object v0, v2, v3
                    new-instance v0, Lzg/k;
                    const-string v1, "HOME_ASSISTANT"
                    const/4 v3, 0x6
                    invoke-direct {v0, v1, v3}, Ljava/lang/Enum;-><init>(Ljava/lang/String; I)V
                    aput-object v0, v2, v3
                    new-instance v0, Lzg/k;
                    const-string v1, "MUSE"
                    const/4 v3, 0x7
                    invoke-direct {v0, v1, v3}, Ljava/lang/Enum;-><init>(Ljava/lang/String; I)V
                    aput-object v0, v2, v3
                    new-instance v0, Lzg/k;
                    const-string v1, "PERPLEXITY"
                    const/16 v3, 0x8
                    invoke-direct {v0, v1, v3}, Ljava/lang/Enum;-><init>(Ljava/lang/String; I)V
                    aput-object v0, v2, v3
                    sput-object v2, Lzg/k;->s:[Lzg/k;
                    move-object v0, v2
                """.trimIndent()
            )
        }

        // ---- 2. 設定清單濾走 Assistant 並排序 ----
        SettingsListFingerprint.method.apply {
            // [49] move-result-object v6（values list）
            addInstructions(
                50,
                """
                    invoke-static {v6}, Lzg/k;->morpheFilterList(Ljava/util/List;)Ljava/util/List;
                    move-result-object v6
                """.trimIndent()
            )
        }

        // ---- 3. 預設值改 Gemini ----
        PrefsClinitFingerprint.method.apply {
            // [1433] sget-object v7, Lzg/k;->r（Assistant 預設）
            addInstructions(
                1434,
                """
                    invoke-static {}, Lzg/k;->values()[Lzg/k;
                    move-result-object v33
                    const/4 v7, 0x1
                    aget-object v7, v33, v7
                """.trimIndent()
            )
        }

        // ---- 4. 設定行分派：新 ordinal sentinel 入 g()，0 映射 Gemini ----
        RowDispatchFingerprint.method.apply {
            replaceInstruction(45, "const v1, 2131231502")
            replaceInstruction(46, "const v3, 2132017709")
            // else 分支 [28] V(key)、[29] q(false)：中間插入 g() call
            // v1=ordinal、v4=this、v6=composer、v0=flags
            addInstructions(
                30,
                """
                    shl-int/lit8 v0, v0, 0x6
                    and-int/lit16 v0, v0, 0x380
                    move v3, v1
                    invoke-virtual {v4, v1, v3, v6, v0}, Lzg/k;->g(I I Lz0/n; I)V
                """.trimIndent()
            )
        }

        // ---- 5. 設定行 render：painter／標籤經 helper ----
        RowRenderFingerprint.method.apply {
            replaceInstruction(
                78,
                "invoke-static {v0, v9, v2}, Lzg/k;->morphePainter(I Lz0/n; I)Lx1/c;"
            )
            replaceInstruction(
                80,
                "invoke-static/range {v27 .. v28}, Lzg/k;->morpheLabel(I Lz0/n;)Ljava/lang/String;"
            )
            replaceInstruction(
                89,
                "invoke-static/range {v27 .. v28}, Lzg/k;->morpheLabel(I Lz0/n;)Ljava/lang/String;"
            )
        }

        // ---- 6. 設定預覽圖示 ----
        PreviewIconFingerprint.method.apply {
            // ordinal 0 映射 Gemini 圖示
            replaceInstruction(16, "const v0, 2131231502")
            // 其他 ordinal 原本 throw，改通用圖示
            replaceInstruction(12, "const v0, 2131231490")
            replaceInstruction(13, "return v0")
            replaceInstruction(14, "nop")
            replaceInstruction(15, "nop")
        }

        // ---- 7. 搜尋列圖示 ----
        SearchBarIconFingerprint.method.apply {
            // ordinal 0 唔再去 Assistant 分支，跌落 helper（映射 Gemini）
            replaceInstruction(91, "nop")
            // 其他 ordinal 原本 throw，改 helper 動態 Uri
            replaceInstruction(
                106,
                "invoke-static {v0}, Lzg/k;->morpheIconUri(I)Landroid/net/Uri;"
            )
            replaceInstruction(107, "move-result-object v10")
            replaceInstruction(108, "return-object v10")
            replaceInstruction(109, "nop")
        }

        // ---- 8. 執行分流 ----
        LaunchAssistantFingerprint.method.apply {
            addInstructions(
                0,
                """
                    invoke-static {p0}, Lzg/k;->morpheLaunch(Landroid/content/Context;)V
                    return-void
                """.trimIndent()
            )
        }
    }
}
