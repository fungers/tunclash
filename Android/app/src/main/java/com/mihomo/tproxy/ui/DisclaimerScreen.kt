package com.mihomo.tproxy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class DisclaimerSection(
    val index: Int,
    val title: String,
    val paragraphs: List<String>
)

private val DISCLAIMER_SECTIONS = listOf(
    DisclaimerSection(
        1,
        "软件性质",
        listOf(
            "本软件是基于 Clash.Meta（mihomo）内核的开源网络代理客户端，仅提供配置管理、规则分流与流量转发等本地工具功能。",
            "本软件自身不提供任何代理服务器、节点、订阅、机场或网络接入服务，也不与任何此类服务的提供商存在合作、代理或担保关系。"
        )
    ),
    DisclaimerSection(
        2,
        "使用说明",
        listOf(
            "任何人基于本软件开展的商业活动，包括付费分发、捆绑销售或作为商业服务的组成部分，均与本软件的开发者无关，开发者不为其提供背书、支持或担保。",
            "您须自行遵守所在国家或地区的法律法规，因违规使用本软件产生的后果由您自行承担。"
        )
    ),
    DisclaimerSection(
        3,
        "用户责任",
        listOf(
            "您应自行确认使用本软件在您所在国家或地区是合法的，并对使用本软件的全部行为及其后果独立承担法律责任。",
            "您导入的订阅、节点与配置由您自行选择和判断，其来源是否合法、内容是否安全、服务是否稳定，均由您与相关提供方自行负责。"
        )
    ),
    DisclaimerSection(
        4,
        "第三方内容",
        listOf(
            "订阅链接、配置文件、规则库、脚本、外部链接及外部资源均由第三方提供，开发者无法也不会对其合法性、准确性、安全性和可用性进行审查或担保。",
            "因使用第三方内容导致的数据泄露、财产损失、账号封禁或其他任何损失，由您与第三方自行解决，开发者不承担任何责任。"
        )
    ),
    DisclaimerSection(
        5,
        "无担保声明",
        listOf(
            "本软件按“现状”和“可用”的原则提供，不附带任何明示或默示的担保，包括但不限于适销性、特定用途适用性、不侵权以及持续可用、无错误、无安全漏洞的担保。",
            "开发者不保证本软件能满足您的需求，也不保证本软件的运行不会中断或不会出现错误。"
        )
    ),
    DisclaimerSection(
        6,
        "责任限制",
        listOf(
            "在适用法律允许的最大范围内，开发者及所有贡献者均不对因使用或无法使用本软件而产生的任何直接、间接、偶然、特殊、惩罚性或后果性损害承担责任，包括但不限于数据丢失、设备损坏、网络异常、业务中断、利润损失或因此引起的任何法律纠纷，即使已被告知发生此类损害的可能性。"
        )
    ),
    DisclaimerSection(
        7,
        "数据收集与隐私",
        listOf(
            "本软件不会收集或上传您的订阅地址、节点信息、配置内容、访问的网站、连接记录、流量内容和日志，这些数据仅保存在您的设备本地，开发者无法获取。",
            "本软件只会在您使用相应功能时访问外部网络，例如更新订阅时访问您提供的订阅链接、检查更新时访问 GitHub。",
            "本软件未集成任何数据统计或遥测上报服务。"
        )
    ),
    DisclaimerSection(
        8,
        "开源协议",
        listOf(
            "本软件基于上游开源项目（De4869/tunclash）衍生定制，并完整保留上游的 MIT License 开源协议发布。您可以依据 MIT 协议自由使用、复制、修改、合并、发布和分发本软件，但须保留原有的版权声明与许可声明。",
            "本软件包含的第三方组件（包括 Clash.Meta / mihomo 内核）分别遵循其各自的开源协议。基于本软件修改或分发的版本所产生的任何问题，与原作者无关。"
        )
    ),
    DisclaimerSection(
        9,
        "声明变更",
        listOf(
            "本声明可能随版本更新而修订，以每个版本附带的内容为准。"
        )
    )
)

@Composable
fun DisclaimerScreen(onBack: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = "免责声明",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = cs.onSurface
            )
        }
        Spacer(Modifier.height(14.dp))
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = cs.surfaceContainerLow
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Gavel,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(22.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "在使用 FhClash（以下简称“本软件”）前，请仔细阅读并充分理解本声明。继续使用即表示您已阅读并理解以下内容；如不同意，请停止使用并卸载本软件。",
                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                        color = cs.onSurfaceVariant
                    )
                }
            }

            DISCLAIMER_SECTIONS.forEach { sec ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(cs.surfaceContainerHigh),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = sec.index.toString(),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = cs.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = sec.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = cs.onSurface
                        )
                    }
                    sec.paragraphs.forEach { p ->
                        Text(
                            text = p,
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                            color = cs.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}
