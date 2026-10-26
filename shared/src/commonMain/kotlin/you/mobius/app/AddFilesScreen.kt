package you.mobius.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.stringResource
import you.mobius.app.resources.Res
import you.mobius.app.resources.add
import you.mobius.app.resources.add_files_title
import you.mobius.app.resources.close
import you.mobius.app.resources.recent_files
import you.mobius.app.resources.recent_files_empty
import you.mobius.app.resources.search_recent_files
import you.mobius.app.resources.selected
import you.mobius.app.resources.upload_files

private val CardColor = Color(0xFF1E1E1E)
private val ControlColor = Color(0xFF2A2A2A)
private val FileIconColor = Color(0xFFA8C7FA)

/**
 * What the page's Files input opens first: Upload files opens the system's file picker, and the
 * files uploaded before can be picked again from Recent. [thumbnail] loads a preview of a recent file.
 */
@Composable
internal fun AddFilesScreen(
    recent: List<RecentFile>,
    multiple: Boolean,
    thumbnail: suspend (RecentFile) -> ImageBitmap?,
    onUpload: () -> Unit,
    onAdd: (List<RecentFile>) -> Unit,
    onClose: () -> Unit,
) {
    var selected by remember { mutableStateOf(emptyList<RecentFile>()) }
    var query by remember { mutableStateOf("") }
    val shown = recent.filter { it.name.contains(query.trim(), ignoreCase = true) }
    val toggle = { file: RecentFile ->
        selected = when {
            file in selected -> selected - file
            multiple -> selected + file
            else -> listOf(file)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(48.dp),
                colors = IconButtonDefaults.iconButtonColors(containerColor = ControlColor),
            ) {
                Icon(CloseIcon, contentDescription = stringResource(Res.string.close), tint = Color.White)
            }
            Text(
                text = stringResource(Res.string.add_files_title),
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                textAlign = TextAlign.Center,
            )
            Box(Modifier.width(72.dp), contentAlignment = Alignment.CenterEnd) {
                if (selected.isNotEmpty()) {
                    Button(
                        onClick = { onAdd(selected) },
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.White),
                    ) {
                        Text(stringResource(Res.string.add), fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onUpload)
                            .padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(UploadIcon, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(24.dp))
                        Text(stringResource(Res.string.upload_files), color = Color.White, fontSize = 18.sp)
                    }
                    HorizontalDivider(color = Color.White.copy(alpha = 0.15f))
                    Text(
                        text = stringResource(Res.string.recent_files),
                        color = Color.White,
                        fontSize = 18.sp,
                        modifier = Modifier.padding(top = 24.dp),
                    )
                }
            }
            if (recent.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = stringResource(Res.string.recent_files_empty),
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 15.sp,
                    )
                }
            }
            items(shown, key = { it.id }) { file ->
                RecentFileCard(file, file in selected, thumbnail) { toggle(file) }
            }
        }

        if (recent.isNotEmpty()) {
            SearchField(query, onQueryChange = { query = it })
        }
    }
}

@Composable
private fun RecentFileCard(
    file: RecentFile,
    selected: Boolean,
    thumbnail: suspend (RecentFile) -> ImageBitmap?,
    onClick: () -> Unit,
) {
    val preview by produceState<ImageBitmap?>(null, file) { value = thumbnail(file) }
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(CardColor)
            .border(if (selected) 2.dp else 1.dp, if (selected) Accent else Color.White.copy(alpha = 0.15f), shape)
            .clickable(onClick = onClick),
    ) {
        val image = preview
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = file.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = file.name,
                color = Color.White,
                fontSize = 17.sp,
                lineHeight = 24.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 20.dp, top = 20.dp, end = 52.dp),
            )
            Icon(
                fileTypeIcon(file.type),
                contentDescription = null,
                tint = FileIconColor,
                modifier = Modifier.align(Alignment.BottomStart).padding(20.dp).size(24.dp),
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp)
                .size(26.dp)
                .clip(CircleShape)
                .background(if (selected) Accent else Color.Black.copy(alpha = 0.6f))
                .border(1.5.dp, if (selected) Accent else Color.White.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    CheckIcon,
                    contentDescription = stringResource(Res.string.selected),
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .height(56.dp)
            .clip(CircleShape)
            .background(ControlColor)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            SearchIcon,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.8f),
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(16.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    stringResource(Res.string.search_recent_files),
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 17.sp,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 17.sp),
                cursorBrush = SolidColor(Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun fileTypeIcon(type: String): ImageVector = when {
    type.startsWith("image/") -> ImageFileIcon
    type.startsWith("video/") -> VideoFileIcon
    type.startsWith("audio/") -> AudioFileIcon
    else -> DocumentIcon
}

/** A 24dp icon from SVG path data. */
private fun icon(name: String, pathData: String): ImageVector = ImageVector.Builder(
    name = name,
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).addPath(pathData = addPathNodes(pathData), fill = SolidColor(Color.White)).build()

private val UploadIcon by lazy {
    icon("Upload", "M5 20h14v-2H5v2zm6-4h2V8.83l3.59 3.58L18 11l-6-6-6 6 1.41 1.41L11 8.83V16z")
}

private val CheckIcon by lazy { icon("Check", "M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z") }

private val SearchIcon by lazy {
    icon(
        "Search",
        "M15.5 14h-.79l-.28-.27C15.41 12.59 16 11.11 16 9.5 16 5.91 13.09 3 9.5 3S3 5.91 3 9.5 5.91 16 9.5 16" +
            "c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5" +
            " 14 7.01 14 9.5 11.99 14 9.5 14z",
    )
}

private val DocumentIcon by lazy {
    icon(
        "Document",
        "M8 16h8v2H8zm0-4h8v2H8zm6-10H6c-1.1 0-2 .9-2 2v16c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 2-2V8l-6-6zm4 18H6V4h7v5h5v11z",
    )
}

private val ImageFileIcon by lazy {
    icon(
        "Image",
        "M19 5v14H5V5h14m0-2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2z" +
            "m-4.86 8.86l-3 3.87L9 13.14 6 17h12l-3.86-5.14z",
    )
}

private val VideoFileIcon by lazy {
    icon(
        "Video",
        "M15 8v8H5V8h10m1-2H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4V7" +
            "c0-.55-.45-1-1-1z",
    )
}

private val AudioFileIcon by lazy {
    icon("Audio", "M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z")
}
