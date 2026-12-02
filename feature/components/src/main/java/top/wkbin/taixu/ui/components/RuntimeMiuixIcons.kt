package top.wkbin.taixu.ui.components

import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.*
import top.yukonga.miuix.kmp.symbol.VariableSymbol

/**
 * Only names whose miuix glyph carries the same meaning are mapped; everything else falls back to
 * the bundled drawable. A near-miss glyph (clock for globe, mind map for model) reads as a bug.
 */
internal fun runtimeIconSymbol(name: RuntimeIconName): VariableSymbol? = when (name) {
    RuntimeIconName.Home -> MiuixIcons.Symbol.HomeScreen
    RuntimeIconName.Settings, RuntimeIconName.NavSettings -> MiuixIcons.Symbol.Settings
    RuntimeIconName.Back -> MiuixIcons.Symbol.Back
    RuntimeIconName.Refresh -> MiuixIcons.Symbol.Refresh
    RuntimeIconName.Close -> MiuixIcons.Symbol.Close1
    RuntimeIconName.Download -> MiuixIcons.Symbol.Download
    RuntimeIconName.Play -> MiuixIcons.Symbol.Play
    RuntimeIconName.More -> MiuixIcons.Symbol.More
    RuntimeIconName.Copy -> MiuixIcons.Symbol.Copy
    RuntimeIconName.Save -> MiuixIcons.Symbol.Save
    RuntimeIconName.Send -> MiuixIcons.Symbol.Send
    RuntimeIconName.Chat, RuntimeIconName.NavMessage -> MiuixIcons.Symbol.Messages
    RuntimeIconName.Camera -> MiuixIcons.Symbol.TakePhoto
    RuntimeIconName.Bookmark -> MiuixIcons.Symbol.Bookmark
    RuntimeIconName.Key -> MiuixIcons.Symbol.Key
    RuntimeIconName.Folder, RuntimeIconName.FolderOpen, RuntimeIconName.Workspace,
    RuntimeIconName.NavRepository -> MiuixIcons.Symbol.Folder
    RuntimeIconName.File, RuntimeIconName.Document -> MiuixIcons.Symbol.File
    RuntimeIconName.Edit, RuntimeIconName.WriteDocument -> MiuixIcons.Symbol.Edit
    RuntimeIconName.Search -> MiuixIcons.Symbol.Search
    RuntimeIconName.Info -> MiuixIcons.Symbol.Info
    RuntimeIconName.Image -> MiuixIcons.Symbol.Image
    RuntimeIconName.VolumeOff -> MiuixIcons.Symbol.VolumeOff
    RuntimeIconName.VolumeOn -> MiuixIcons.Symbol.VolumeUp
    RuntimeIconName.Update -> MiuixIcons.Symbol.Update
    RuntimeIconName.Tune -> MiuixIcons.Symbol.Tune
    RuntimeIconName.Community -> MiuixIcons.Symbol.Community
    RuntimeIconName.Link -> MiuixIcons.Symbol.Link
    RuntimeIconName.Alarm -> MiuixIcons.Symbol.Alarm
    RuntimeIconName.Phone -> MiuixIcons.Symbol.Phone
    RuntimeIconName.ChevronRight -> MiuixIcons.Symbol.ChevronForward
    RuntimeIconName.ChevronDown -> MiuixIcons.Symbol.PageDown
    RuntimeIconName.ChevronUp -> MiuixIcons.Symbol.PageUp
    RuntimeIconName.NavDashboard -> MiuixIcons.Symbol.GridView
    RuntimeIconName.Trash -> MiuixIcons.Symbol.Delete
    RuntimeIconName.Check -> MiuixIcons.Symbol.Ok
    RuntimeIconName.Plus -> MiuixIcons.Symbol.Add
    RuntimeIconName.List -> MiuixIcons.Symbol.ListView
    RuntimeIconName.Palette -> MiuixIcons.Symbol.Theme
    RuntimeIconName.FolderDownload -> MiuixIcons.Symbol.FileDownloads
    RuntimeIconName.Visibility -> MiuixIcons.Symbol.Show
    RuntimeIconName.VisibilityOff -> MiuixIcons.Symbol.Hide
    RuntimeIconName.Mail -> MiuixIcons.Symbol.Email
    RuntimeIconName.History -> MiuixIcons.Symbol.RecentTasks
    RuntimeIconName.Checklist -> MiuixIcons.Symbol.Tasks
    RuntimeIconName.Reverse -> MiuixIcons.Symbol.Undo
    RuntimeIconName.Menu, RuntimeIconName.PanelLeftClose -> MiuixIcons.Symbol.Sidebar
    else -> null
}
