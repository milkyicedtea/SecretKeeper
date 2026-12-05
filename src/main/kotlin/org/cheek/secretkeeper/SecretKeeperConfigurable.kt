package org.cheek.secretkeeper

import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.bind
import com.intellij.ui.dsl.builder.bindIntValue
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.bindValue
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.rows
import com.intellij.ui.dsl.builder.selected

class SecretKeeperConfigurable(private val project: Project) : BoundConfigurable("SecretKeeper") {
    private val settings = SecretKeeperSettings.getInstance()

    override fun createPanel(): DialogPanel {
        val state = settings.state
        return panel {
            group("Protection Mode") {
                buttonsGroup {
                    row {
                        radioButton("Blur", ProtectionMode.BLUR)
                            .comment("Hide the whole file until you confirm that you want to see it.")
                    }
                    row {
                        radioButton("Mask", ProtectionMode.MASK)
                            .comment("Show the file, but replace every value with ••••••. Click a value to reveal it.")
                    }
                }.bind(state::mode)
                row { checkBox("Always use Blur in Presentation Mode").bindSelected(state::blurInPresentationMode) }
            }

            group("Sensitive Files") {
                row {
                    textArea().label("Patterns (one glob per line, ! excludes):", LabelPosition.TOP)
                        .rows(8).align(AlignX.FILL).bindText(state::filePatterns)
                }
                row {
                    textArea().label("Never treat as sensitive:", LabelPosition.TOP)
                        .rows(4).align(AlignX.FILL).bindText(state::allowPatterns)
                }
                row {
                    comment(
                        "Patterns without <code>/</code> match file names; patterns with <code>/</code> match paths from the project root. " +
                            "Supports <code>*</code>, <code>**</code>, <code>?</code> and <code>{a,b}</code>. A <code>${SensitiveFileMatcher.DOT_FILE}</code> " +
                            "file in the project root adds team-shared patterns in the same format.",
                    )
                }
            }

            group("Secret Detection") {
                lateinit var detect: Cell<JBCheckBox>
                row {
                    detect = checkBox("Detect secrets in all files (inspection and commit check)").bindSelected(state::contextScanEnabled)
                }
                indent {
                    row { checkBox("Mask detected secrets in editors").bindSelected(state::maskDetectedSecrets) }
                    row {
                        val entropy = checkBox("Flag random-looking strings").bindSelected(state::entropyEnabled)
                        spinner(3.0..6.0, 0.1).label("Entropy threshold:").bindValue(state::entropyThreshold).enabledIf(entropy.selected)
                        spinner(12..256, 1).label("Min length:").bindIntValue(state::entropyMinLength).enabledIf(entropy.selected)
                    }
                    row {
                        textArea().label("Custom rules, one per line (\"id: regex\" or a bare regex):", LabelPosition.TOP)
                            .rows(4).align(AlignX.FILL).bindText(state::customRules)
                            .validationOnApply { area -> SecretDetection.parseCustomRules(area.text).errors.firstOrNull()?.let { error(it) } }
                    }
                    row {
                        checkBox("Also use rules from ${SecretScanner.GITLEAKS_FILE} in the project root").bindSelected(state::useGitLeaksConfig)
                    }
                    SecretScanner.getInstance(project).gitleaksSummary()?.let { summary -> row { comment(summary) } }
                }.enabledIf(detect.selected)
            }

            group("Re-hide") {
                row { checkBox("When the IDE loses focus").bindSelected(state::rehideOnFocusLoss) }
                row { checkBox("When switching editor tabs").bindSelected(state::rehideOnTabSwitch) }
                row {
                    spinner(0..240, 1).label("After being idle for:").bindIntValue(state::rehideIdleMinute)
                    label("minutes (0 = never)")
                }
                row {
                    val shortcut = KeymapUtil.getFirstKeyboardShortcutText("SecretKeeper.HideAll").ifEmpty { "no shortcut" }
                    comment("Hide everything now: Tools | SecretKeeper | Hide All Secrets ($shortcut).")
                }
            }

            group("Git") {
                row { checkBox("Check commits for sensitive files and new secrets").bindSelected(state::commitCheckEnabled) }
                row { checkBox("Warn on project open about sensitive files missing from .gitignore").bindSelected(state::gitignoreAuditEnabled) }
            }

            group("Clipboard") {
                row { checkBox("Ask before copying text that contains a secret").bindSelected(state::warnOnCopy) }
            }

            if (!project.isDefault) {
                val projectState = SecretKeeperProjectState.getInstance(project)
                group("This Project") {
                    row {
                        val trusted = label(trustedFilesText(projectState))
                        button("Forget") {
                            projectState.forgetTrustedFiles()
                            trusted.component.text = trustedFilesText(projectState)
                            ProtectionController.getInstance().reprotect(project)
                            SecretMasker.getInstance().refreshAll()
                        }
                    }
                    row {
                        checkBox("Check .gitignore when this project opens")
                            .bindSelected({ !projectState.state.gitignoreAuditDismissed }, { projectState.state.gitignoreAuditDismissed = !it })
                    }
                }
            }
        }
    }

    override fun apply() {
        super.apply()
        settings.changed()
    }

    private fun trustedFilesText(state: SecretKeeperProjectState) =
        "Files marked \"don't ask again\": ${state.state.trustedFiles.size}"
}
