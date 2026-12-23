package com.rescanta.chatredraws;

import java.util.Arrays;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.ScriptEvent;
import net.runelite.api.events.ClientTick;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.JavaScriptCallback;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;

/**
 * The chatbox listens to a list of variables (filters, colors) and redraws every message when one of them is
 * updated. That also happens on most weapon switches, with all of them unchanged. This puts a check in front: the
 * game's own script only runs when one of the variables differs from what it was at the last redraw.
 * New messages take another way and are not affected.
 */
@Slf4j
@PluginDescriptor(
	name = "Fewer Chat Redraws",
	description = "Does not redraw the whole chat on a weapon switch, when nothing in it has changed",
	tags = {"chat", "performance", "fps"}
)
public class FewerChatRedrawsPlugin extends Plugin
{
	/** The script that redraws all messages, ChatBuilder in RuneLite */
	private static final int REBUILD_CHATBOX = 84;
	/** The script the chatbox runs when a variable it listens to was updated */
	private static final int CHATBOX_VAR_TRANSMIT = 924;

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	private final JavaScriptCallback check = this::onVarTransmit;

	// Client thread only
	private boolean on;
	private Widget chatbox;
	private Object[] listener;
	private int[] variables;
	/** The variables at the last redraw, null if not known */
	private int[] drawnWith;
	private int skipped;
	private int passed;

	@Override
	protected void startUp()
	{
		clientThread.invoke(() ->
		{
			on = true;
			drawnWith = null;
		});
	}

	@Override
	protected void shutDown()
	{
		clientThread.invoke(() ->
		{
			on = false;
			if (chatbox != null && isCheck(chatbox.getOnVarTransmitListener()))
			{
				chatbox.setOnVarTransmitListener(listener);
			}
			chatbox = null;
			log.info("Chat redraws skipped: {}, let through: {}", skipped, passed);
		});
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		drawnWith = null;
	}

	/** The game makes the chatbox anew at login and when the layout changes, so look each time */
	@Subscribe
	public void onClientTick(ClientTick event)
	{
		Widget widget = on ? client.getWidget(InterfaceID.Chatbox.UNIVERSE) : null;
		if (widget == null)
		{
			return;
		}
		Object[] current = widget.getOnVarTransmitListener();
		int[] triggers = widget.getVarTransmitTrigger();
		if (current == null || current.length == 0 || !Integer.valueOf(CHATBOX_VAR_TRANSMIT).equals(current[0])
			|| triggers == null || triggers.length == 0)
		{
			// Ours already, or not what we know
			return;
		}
		if (widget != chatbox || !Arrays.equals(triggers, variables))
		{
			drawnWith = null;
		}
		chatbox = widget;
		listener = current.clone();
		variables = triggers.clone();
		widget.setOnVarTransmitListener(check);
		log.debug("Watching the chatbox, {} variables", variables.length);
	}

	@Subscribe
	public void onScriptPostFired(ScriptPostFired event)
	{
		if (event.getScriptId() == REBUILD_CHATBOX && variables != null)
		{
			drawnWith = read();
		}
	}

	private void onVarTransmit(ScriptEvent event)
	{
		int[] now = read();
		if (Arrays.equals(now, drawnWith))
		{
			skipped++;
			log.debug("Skipped a chat redraw, {} so far", skipped);
			return;
		}
		passed++;
		client.createScriptEventBuilder(listener).setSource(event.getSource()).build().run();
		drawnWith = now;
	}

	private int[] read()
	{
		int[] values = new int[variables.length];
		for (int i = 0; i < values.length; i++)
		{
			values[i] = client.getVarpValue(variables[i]);
		}
		return values;
	}

	private boolean isCheck(Object[] current)
	{
		return current != null && current.length > 0 && current[0] == check;
	}
}
