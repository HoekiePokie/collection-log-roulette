# Collection Log Roulette

A RuneLite plugin that picks which collection log page, or which specific missing item, to work on next. Tick the categories you are in the mood for, press Spin, and a roll plays out on the game screen.

It reads the collection log of any player from [RuneProfile](https://www.runeprofile.com), using the name you type into the side panel. It does **not** use the character you are logged in as, so you can roll for an alt or a friend.

## How to use

1. Open the Collection Log Roulette side panel.
2. Type a RuneProfile name and press **Load** (or Enter). If the box is empty you get an error saying no username was entered.
3. Choose **Activity** or **Specific item** (see below) and tick the categories you want.
4. Press **Spin**. While you are logged in, the roll plays on the game screen. Left-click or press SPACE to close it.
5. The side panel keeps the result, including what is still missing, and an **Open wiki page** button.

## Modes

- **Activity**: lands on a collection log page, for example Maggot King.
- **Specific item**: lands on one item you are missing, for example Elder venator fang. The result says which pages it drops from.

Items you already own are never offered, and completed pages are never included.

## Categories and chances

Tick or untick Bosses, Raids, Clues, Minigames and Other. Only pages and items under ticked categories go into the roll.

By default every ticked category is **equally likely**, even though some have far more entries than others. A clue page is as likely as a boss page. You can turn this off with **Equal chance per category**.

**Advanced** lets you set a chance multiplier per category. 1.0 is normal, 2.0 is twice as likely, and 0 removes the category.

## The roll

An old-school style panel shows a page of slots filled from your ticked categories. A cursor hops between them, slows down and lands on the winner, which then grows in the middle with its name and where it drops from. Slot corners show the category colour.

## Settings

- **Exclude 'All Pets' page**: skips the All Pets page, which repeats pets from other pages.
- **Weight pages by missing items**: activity mode only. Pages with more missing items are more likely.
- **Show roll on game screen**: turn the game-screen roll off. The result still appears in the side panel.
- **Keep result on screen (seconds)**: how long the result stays if you do not close it. Left-click or press SPACE to close it sooner.

## Good to know

- The collection log data is only as fresh as the player's last RuneProfile sync. Open your collection log in game with the RuneProfile plugin to update it.
- The RuneProfile profile must exist and be public.
- The roll only plays while you are logged in. Otherwise the result is shown in the side panel only.

## Network requests and privacy

When you press Load or Spin, the plugin requests `https://api.runeprofile.com/v1/accounts/<name>/collection-log` for the name you entered. That is the only external request it makes. Nothing else is sent, and the plugin does not read your own character's data. The last name you looked up is saved in your RuneLite settings.

## Credits

Collection log data comes from [RuneProfile](https://www.runeprofile.com). Old School RuneScape is a trademark of Jagex Ltd. This plugin is not affiliated with Jagex or RuneProfile.

## License

BSD 2-Clause. See the LICENSE file.