package com.marrow.mc264;

import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.components.EditBox;

/**
 * Zero-reflection field-accessor interface woven onto
 * {@code net.minecraft.client.gui.screens.ChatScreen} by {@code Mc264Hooks}.
 * Client-only; inherited by {@code InBedChatScreen}.
 */
public interface ChatScreenAccess {
    /** Reads protected {@code ChatScreen.input}. */
    EditBox marrow$getInput();

    /** Reads private {@code ChatScreen.commandSuggestions}. */
    CommandSuggestions marrow$getCommandSuggestions();
}
