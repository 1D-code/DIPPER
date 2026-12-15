package com.example.dipperproxy

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A real slide-in sidebar built from plain framework views (no AndroidX DrawerLayout
 *  dependency), listing saved projects. Tapping one makes it the active scope everywhere
 *  in Dipper; long-press to rename or delete. */
object ProjectSidebar {

    fun show(activity: Activity, onChanged: () -> Unit) {
        val decor = activity.window.decorView as ViewGroup
        fun dp(v: Int) = Dipper.dp(activity, v)
        val panelWidth = (activity.resources.displayMetrics.widthPixels * 0.8).toInt().coerceAtMost(dp(340))

        val scrim = View(activity).apply {
            setBackgroundColor(0xAA000000.toInt())
            alpha = 0f
        }
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Dipper.card)
        }

        lateinit var close: () -> Unit

        fun rebuild() {
            panel.removeAllViews()
            panel.addView(TextView(activity).apply {
                text = "PROJECTS"
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Dipper.blue)
                letterSpacing = 0.12f
                setPadding(dp(16), dp(20), dp(16), dp(10))
            })
            panel.addView(TextView(activity).apply {
                text = "Saved scopes. Tapping one replaces the active scope everywhere in Dipper."
                textSize = 11f
                setTextColor(Dipper.muted)
                setPadding(dp(16), 0, dp(16), dp(14))
            })

            val active = ProjectManager.activeName(activity)
            val projects = ProjectManager.load(activity)
            val listCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, dp(10), 0)
            }
            for (p in projects) {
                listCol.addView(
                    projectRow(activity, p, p.name == active,
                        onTap = {
                            FlowText.saveScope(activity, p.scope.split("\n"))
                            ProjectManager.setActiveName(activity, p.name)
                            onChanged()
                            rebuild()
                        },
                        onLongPress = { manageDialog(activity, p, projects) { onChanged(); rebuild() } }
                    ),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { bottomMargin = dp(6) }
                )
            }
            if (projects.isEmpty()) {
                listCol.addView(TextView(activity).apply {
                    text = "No saved projects yet."
                    textSize = 12f
                    setTextColor(Dipper.muted)
                    setPadding(dp(6), dp(10), dp(6), dp(10))
                })
            }
            panel.addView(
                ScrollView(activity).apply { addView(listCol) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            )

            panel.addView(
                Dipper.button(activity, "+ Save Current Scope As...", Dipper.purple, Color.WHITE).apply {
                    setOnClickListener { promptNewProject(activity, projects) { onChanged(); rebuild() } }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply {
                    leftMargin = dp(16); rightMargin = dp(16); topMargin = dp(10); bottomMargin = dp(18)
                }
            )
        }

        decor.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        decor.addView(
            panel,
            FrameLayout.LayoutParams(panelWidth, ViewGroup.LayoutParams.MATCH_PARENT).apply { gravity = Gravity.START }
        )
        rebuild()

        panel.translationX = -panelWidth.toFloat()
        scrim.animate().alpha(1f).setDuration(200).start()
        panel.animate().translationX(0f).setDuration(220).start()

        close = {
            panel.animate().translationX(-panelWidth.toFloat()).setDuration(200)
                .withEndAction { decor.removeView(panel); decor.removeView(scrim) }
                .start()
            scrim.animate().alpha(0f).setDuration(200).start()
        }
        scrim.setOnClickListener { close() }
    }

    private fun projectRow(activity: Activity, p: Project, active: Boolean, onTap: () -> Unit, onLongPress: () -> Unit): View {
        fun dp(v: Int) = Dipper.dp(activity, v)
        val name = TextView(activity).apply {
            text = p.name
            textSize = 14f
            setTextColor(if (active) Dipper.bg else Dipper.textColor)
            typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        val detail = TextView(activity).apply {
            val hosts = p.scope.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            text = if (hosts.isEmpty()) "All hosts" else hosts.joinToString(", ")
            textSize = 10f
            setTextColor(if (active) Dipper.bg else Dipper.muted)
            maxLines = 1
        }
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(name)
            addView(detail)
        }
        return LinearLayout(activity).apply {
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = Dipper.rippleRounded(activity, if (active) Dipper.purple else Dipper.card2, 10)
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            setOnClickListener { onTap() }
            setOnLongClickListener { onLongPress(); true }
        }
    }

    private fun promptNewProject(activity: Activity, projects: MutableList<Project>, onDone: () -> Unit) {
        val input = EditText(activity).apply {
            hint = "Project name, e.g. Client A"
            setHintTextColor(Dipper.muted)
            setTextColor(Dipper.textColor)
        }
        AlertDialog.Builder(activity, Dipper.DARK_DIALOG)
            .setTitle("Save current scope as a project")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                val scope = FlowText.loadScope(activity).joinToString("\n")
                projects.removeAll { it.name == name }
                projects.add(Project(name, scope))
                ProjectManager.save(activity, projects)
                ProjectManager.setActiveName(activity, name)
                onDone()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun manageDialog(activity: Activity, p: Project, projects: MutableList<Project>, onDone: () -> Unit) {
        AlertDialog.Builder(activity, Dipper.DARK_DIALOG)
            .setTitle(p.name)
            .setItems(arrayOf("Rename", "Delete")) { _, which ->
                when (which) {
                    0 -> {
                        val input = EditText(activity).apply {
                            setText(p.name)
                            setTextColor(Dipper.textColor)
                        }
                        AlertDialog.Builder(activity, Dipper.DARK_DIALOG)
                            .setTitle("Rename project")
                            .setView(input)
                            .setPositiveButton("Save") { _, _ ->
                                val newName = input.text.toString().trim()
                                if (newName.isNotEmpty()) p.name = newName
                                ProjectManager.save(activity, projects)
                                onDone()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    1 -> {
                        projects.remove(p)
                        ProjectManager.save(activity, projects)
                        onDone()
                    }
                }
            }
            .show()
    }
}
