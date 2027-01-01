package com.github.beansoft.idea;

import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUiKind;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import org.jetbrains.annotations.NotNull;

/**
 * Programmatically runs an {@link AnAction} the way the platform expects in 2024.3+:
 * {@code AnAction.actionPerformed} is {@code @OverrideOnly}, {@code AnActionEvent.createFromDataContext} is scheduled
 * for removal and {@code ActionUtil.invokeAction(AnAction, DataContext, ...)} is deprecated, so build the event with
 * {@link AnActionEvent#createEvent} and dispatch through {@link ActionUtil#performAction} (which also runs
 * {@code update()} and the action listeners/callbacks).
 */
public final class ActionInvoker {
    private ActionInvoker() {
    }

    public static void invoke(@NotNull AnAction action, @NotNull DataContext dataContext) {
        AnActionEvent event = AnActionEvent.createEvent(action, dataContext, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, null);
        ActionUtil.performAction(action, event);
    }
}
