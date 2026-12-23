package org.panelweft.api;

public sealed interface Content permits TextContent, ImageContent, NovelContent, PageLayout {}
