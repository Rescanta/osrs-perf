package net.runelite.rlawt;

import java.awt.Component;

/** Stands in for the window: the GPU plugin's screen is framebuffer 0, which does not exist off screen. */
public final class AWTContext
{
	public static int screen;

	public static void loadNatives()
	{
	}

	public AWTContext(Component c)
	{
	}

	public int getFramebuffer(boolean front)
	{
		return screen;
	}

	public int getBufferMode()
	{
		return 0x8CE0;
	}

	public int setSwapInterval(int i)
	{
		return i;
	}

	public void swapBuffers()
	{
	}

	public void destroy()
	{
	}
}
