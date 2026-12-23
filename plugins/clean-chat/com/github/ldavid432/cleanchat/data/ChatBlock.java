package com.github.ldavid432.cleanchat.data;

import com.github.ldavid432.cleanchat.CleanChatChannelsConfig;
import static com.github.ldavid432.cleanchat.util.CleanChatUtil.CLAN_INSTRUCTION_MESSAGE;
import com.github.ldavid432.cleanchat.util.CleanChatUtil;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.AllArgsConstructor;
import net.runelite.client.util.Text;

@AllArgsConstructor
public enum ChatBlock
{
	CLAN_INSTRUCTION(
		CleanChatChannelsConfig::removeClanInstruction,
		CLAN_INSTRUCTION_MESSAGE
	),
	GUEST_CLAN_INSTRUCTION(
		CleanChatChannelsConfig::removeGuestClanInstruction,
		// "You are now a guest of x" is also included in this message, they are separated by a <br>
		"To talk, start each line of chat with /// or /gc"
	),
	GUEST_CLAN_RECONNECTING(
		CleanChatChannelsConfig::removeGuestClanReconnecting,
		"Attempting to reconnect to guest channel automatically..."
	),
	GROUP_IRON_INSTRUCTION(
		CleanChatChannelsConfig::removeGroupIronInstruction,
		"To talk in your Ironman Group's channel"
	),
	FRIENDS_CHAT_INSTRUCTION(
		CleanChatChannelsConfig::removeFriendsChatStartup,
		"To talk, start each line of chat with the / symbol."
	),
	FRIENDS_CHAT_ATTEMPTING(
		CleanChatChannelsConfig::removeFriendsAttempting,
		"Attempting to join chat-channel..."
	),
	FRIENDS_CHAT_NOW_TALKING(
		CleanChatChannelsConfig::removeFriendsNowTalking,
		"Now talking in chat-channel"
	),
	WELCOME(
		CleanChatChannelsConfig::removeWelcome,
		"Welcome to Old School RuneScape."
	),
	DRAGON_HARPOON(
		CleanChatChannelsConfig::hideSpecs,
		"Here fishy fishies!"
	),
	DRAGON_PICK(
		CleanChatChannelsConfig::hideSpecs,
		"Smashing!"
	),
	DRAGON_AXE(
		CleanChatChannelsConfig::hideSpecs,
		"Chop chop!"
	),
	DRAGON_BATTLEAXE(
		CleanChatChannelsConfig::hideSpecs,
		"Raarrrrrgggggghhhhhhh!"
	),
	;

	public boolean isEnabled(CleanChatChannelsConfig config)
	{
		return isEnabled.apply(config);
	}

	public boolean appliesTo(CleanChatChannelsConfig config, String message)
	{
		return isEnabled(config) && Text.removeTags(message).contains(this.message);
	}

	// Nearly every message matches none, so look at the config for the rest only
	private static final Map<String, List<ChatBlock>> MATCHES = CleanChatUtil.lruMap(2048);

	/**
	 * Whether any enabled block applies to the message
	 */
	public static boolean anyAppliesTo(CleanChatChannelsConfig config, String message)
	{
		List<ChatBlock> matches = MATCHES.get(message);
		if (matches == null)
		{
			String text = Text.removeTags(message);
			matches = Arrays.stream(values()).filter(block -> text.contains(block.message)).collect(Collectors.toList());
			MATCHES.put(message, matches);
		}
		return matches.stream().anyMatch(block -> block.isEnabled(config));
	}

	private final Function<CleanChatChannelsConfig, Boolean> isEnabled;
	private final String message;
}
