package com.example;

import com.logroulette.LogRoulettePlugin;
import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

public class ExamplePluginTest
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(LogRoulettePlugin.class);
		RuneLite.main(args);
	}
}