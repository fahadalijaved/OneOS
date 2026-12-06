.class Loneos/sysui/OneOSDt2s$2;
.super Ljava/lang/Object;
.source "OneOSDt2s.java"

# interfaces
.implements Landroid/view/View$OnLayoutChangeListener;


# annotations
.annotation system Ldalvik/annotation/EnclosingClass;
    value = Loneos/sysui/OneOSDt2s;
.end annotation

.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = 0x0
    name = null
.end annotation


# direct methods
.method constructor <init>()V
    .locals 0

    .line 198
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method


# virtual methods
.method public onLayoutChange(Landroid/view/View;IIIIIIII)V
    .locals 0

    .line 202
    const-string p2, "OneOSDt2s"

    :try_start_0
    invoke-virtual {p1}, Landroid/view/View;->getResources()Landroid/content/res/Resources;

    move-result-object p3

    .line 203
    const-string p4, "keyguard_indication_margin_bottom"

    const-string p5, "dimen"

    invoke-virtual {p1}, Landroid/view/View;->getContext()Landroid/content/Context;

    move-result-object p6

    invoke-virtual {p6}, Landroid/content/Context;->getPackageName()Ljava/lang/String;

    move-result-object p6

    invoke-virtual {p3, p4, p5, p6}, Landroid/content/res/Resources;->getIdentifier(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)I

    move-result p4

    .line 204
    invoke-virtual {p1}, Landroid/view/View;->getRootView()Landroid/view/View;

    move-result-object p5

    invoke-virtual {p5}, Landroid/view/View;->getHeight()I

    move-result p5

    .line 205
    if-eqz p4, :cond_3

    if-lez p5, :cond_3

    invoke-virtual {p1}, Landroid/view/View;->getHeight()I

    move-result p6

    if-gtz p6, :cond_0

    goto/16 :goto_0

    .line 206
    :cond_0
    const/4 p6, 0x2

    new-array p6, p6, [I

    .line 207
    invoke-virtual {p1, p6}, Landroid/view/View;->getLocationInWindow([I)V

    .line 208
    const/4 p7, 0x1

    aget p6, p6, p7

    int-to-float p6, p6

    invoke-virtual {p1}, Landroid/view/View;->getTranslationY()F

    move-result p8

    sub-float/2addr p6, p8

    .line 209
    invoke-virtual {p3, p4}, Landroid/content/res/Resources;->getDimensionPixelSize(I)I

    move-result p4

    sub-int p4, p5, p4

    int-to-float p4, p4

    invoke-virtual {p3}, Landroid/content/res/Resources;->getDisplayMetrics()Landroid/util/DisplayMetrics;

    move-result-object p3

    iget p3, p3, Landroid/util/DisplayMetrics;->density:F

    const/high16 p8, 0x42000000    # 32.0f

    mul-float/2addr p3, p8

    sub-float/2addr p4, p3

    .line 210
    int-to-float p3, p5

    const/high16 p8, 0x40000000    # 2.0f

    div-float/2addr p3, p8

    cmpl-float p3, p6, p3

    const/4 p8, 0x0

    if-lez p3, :cond_1

    invoke-virtual {p1}, Landroid/view/View;->getHeight()I

    move-result p3

    int-to-float p3, p3

    add-float/2addr p3, p6

    sub-float/2addr p4, p3

    invoke-static {p8, p4}, Ljava/lang/Math;->min(FF)F

    move-result p8

    .line 211
    :cond_1
    invoke-static {p1}, Loneos/sysui/OneOSDt2s;->-$$Nest$smambient(Landroid/view/View;)[F

    move-result-object p3

    .line 212
    aget p4, p3, p7

    sub-float/2addr p4, p8

    invoke-static {p4}, Ljava/lang/Math;->abs(F)F

    move-result p4

    const/high16 p9, 0x3f000000    # 0.5f

    cmpl-float p4, p4, p9

    if-lez p4, :cond_2

    .line 213
    aput p8, p3, p7

    .line 214
    const/4 p4, 0x0

    aget p3, p3, p4

    invoke-virtual {p1, p3}, Landroid/view/View;->setTranslationY(F)V

    .line 215
    invoke-static {p1}, Ljava/lang/System;->identityHashCode(Ljava/lang/Object;)I

    move-result p3

    invoke-static {p3}, Ljava/lang/Integer;->toHexString(I)Ljava/lang/String;

    move-result-object p3

    neg-float p4, p8

    float-to-int p4, p4

    float-to-int p6, p6

    .line 216
    invoke-virtual {p1}, Landroid/view/View;->getHeight()I

    move-result p1

    new-instance p7, Ljava/lang/StringBuilder;

    invoke-direct {p7}, Ljava/lang/StringBuilder;-><init>()V

    const-string p8, "Now Playing line "

    invoke-virtual {p7, p8}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p7

    invoke-virtual {p7, p3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p3

    const-string p7, " moved up "

    invoke-virtual {p3, p7}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p3

    invoke-virtual {p3, p4}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    move-result-object p3

    const-string p4, " px (window "

    invoke-virtual {p3, p4}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p3

    invoke-virtual {p3, p5}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    move-result-object p3

    const-string p4, ", top "

    invoke-virtual {p3, p4}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p3

    invoke-virtual {p3, p6}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    move-result-object p3

    const-string p4, ", height "

    invoke-virtual {p3, p4}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p3

    invoke-virtual {p3, p1}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    move-result-object p1

    const-string p3, ")"

    invoke-virtual {p1, p3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p1

    invoke-virtual {p1}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object p1

    .line 215
    invoke-static {p2, p1}, Landroid/util/Log;->d(Ljava/lang/String;Ljava/lang/String;)I
    :try_end_0
    .catch Ljava/lang/RuntimeException; {:try_start_0 .. :try_end_0} :catch_0

    .line 220
    :cond_2
    goto :goto_1

    .line 205
    :cond_3
    :goto_0
    return-void

    .line 218
    :catch_0
    move-exception p1

    .line 219
    const-string p3, "Now Playing line"

    invoke-static {p2, p3, p1}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I

    .line 221
    :goto_1
    return-void
.end method
