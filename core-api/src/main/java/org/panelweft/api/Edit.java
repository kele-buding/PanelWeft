package org.panelweft.api;

public sealed interface Edit permits AssetEdit, NovelEdit, ShotOrder, PageOrder, PageEdit, Swap {}
