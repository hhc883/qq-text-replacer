package com.tencent.qqnt.aio.menu.ui;

import com.tencent.mobileqq.aio.msg.AIOMsgItem;

/**
 * Compile-time stub of QQ's long-press menu item base class.
 *
 * Observed layout in Android QQNT 9.2.90 - 9.3.85 (public QQNT-Patcher sources):
 *   public abstract class f {
 *       public f(AIOMsgItem item);
 *       public abstract int b();          // icon resource id
 *       public abstract int c();          // item id
 *       public AIOMsgItem d();            // bound message
 *       public abstract String e();       // item type tag
 *       public abstract String f();       // title
 *       public abstract void h();         // click handler
 *   }
 *
 * This stub is used only on the compile classpath and is NOT included in the helper dex.
 * At runtime the helper class is loaded with QQ's ClassLoader as its parent, so it links
 * against QQ's real class. If a QQ build renames/changes this class, loading the helper
 * fails cleanly and the module logs that per-message editing is unavailable.
 */
public abstract class f {
    public f(AIOMsgItem item) {
    }

    public abstract int b();

    public abstract int c();

    public AIOMsgItem d() {
        return null;
    }

    public abstract String e();

    public abstract String f();

    public abstract void h();
}
