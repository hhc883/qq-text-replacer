package com.example.qqtextreplacer.helper;

import com.tencent.mobileqq.aio.msg.AIOMsgItem;
import com.tencent.qqnt.aio.menu.ui.f;

/**
 * Menu item injected into QQ's long-press menu.
 *
 * This class is compiled to a tiny standalone dex (see build_helper.py) and loaded at runtime by
 * an InMemoryDexClassLoader whose parent is QQ's ClassLoader, so it links against QQ's real
 * menu item base class (com.tencent.qqnt.aio.menu.ui.f). It only talks to the module through the
 * Runnable passed to its constructor, therefore the helper dex has no reference to module classes.
 */
public final class EditableMessageMenuItem extends f {

    private final String title;
    private final int iconResId;
    private final int itemId;
    private final Runnable action;

    public EditableMessageMenuItem(
            AIOMsgItem item,
            String title,
            int iconResId,
            int itemId,
            Runnable action
    ) {
        super(item);
        this.title = title;
        this.iconResId = iconResId;
        this.itemId = itemId;
        this.action = action;
    }

    @Override
    public int b() {
        return iconResId;
    }

    @Override
    public int c() {
        return itemId;
    }

    @Override
    public String e() {
        return "QQTextReplacerEditItem";
    }

    @Override
    public String f() {
        return title;
    }

    @Override
    public void h() {
        if (action != null) {
            action.run();
        }
    }
}
