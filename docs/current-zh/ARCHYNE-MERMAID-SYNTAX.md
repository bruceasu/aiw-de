# Archyne／Mermaid 語法與例子

Mermaid 用文字定義圖。Archyne 讀取同一段文字，用畫布編輯支援的圖種。AIW-DE 目前內建 Mermaid 12.4.1 和 Archyne 1.8.0-alpha.1。下列例子以任務交付和驗收為背景。

## 在 AIW-DE 使用

1. 打開「任務 → 新建任務」。使用「Mermaid 模板」，或貼上整個以三個反引號加 `mermaid` 起頭的程式碼區塊。圖種宣告放在區塊第一行，例如 `flowchart LR`。
2. 用「預覽」或「雙欄」睇圖。要拖曳形狀和調整連線，用「圖形畫布」，選擇要編輯的圖塊。
3. 完成後按「寫回草稿」。想把檔案單獨保存，可用「下載 .md」；Archyne 的 `.mmd` 檔則只放圖的原文，不加 Markdown 圍欄。

畫布支援下文的流程圖、時序圖、狀態圖、類圖、ER 圖及架構圖。甘特圖和思維導圖可預覽，改圖時編輯 Mermaid 原文。[Archyne 1.8 的畫布範圍](https://github.com/archyne/archyne/blob/v1.8.0-alpha.1/README.md#current-scope)

## 流程圖

`LR` 從左至右，`TD` 從上至下。每個節點可有固定 ID 和顯示名稱。`[文字]` 是矩形，`(文字)` 是圓角框，`{文字}` 是判斷節點。`-->|文字|` 給連線加上標籤。

```mermaid
flowchart LR
    draft["整理任務說明"] --> check{"證據齊全？"}
    check -->|齊全| accept["交經理核對"]
    check -->|缺少| supplement("補上證據")
    supplement --> check
```

需要區分分組可用 `subgraph` 和 `end`；要指向名為 end 的節點時用其他 ID，例如 `finish["end"]`。[Mermaid 流程圖語法](https://mermaid.js.org/syntax/flowchart.html)

## 時序圖

`participant ID as 名稱` 宣告參與者。`->>` 發送訊息，`-->>` 回傳結果。`alt / else / end` 表示不同結果的分支。

```mermaid
sequenceDiagram
    participant M as 經理
    participant W as 驗收員
    M->>W: 提交驗收任務與交接資料
    alt 證據足夠
        W-->>M: 交付驗收報告
    else 證據不足
        W-->>M: 回報欠缺項目
    end
```

[Mermaid 時序圖語法](https://mermaid.js.org/syntax/sequenceDiagram.html)

## 狀態圖

`[*]` 表示起點或終點。用 `-->` 表示狀態轉換，冒號後的文字說明觸發條件。

```mermaid
stateDiagram-v2
    [*] --> Ready
    Ready --> Running: 員工開始
    Running --> Completed: 交付報告
    Running --> Failed: 執行失敗
    Completed --> [*]
    Failed --> [*]
```

[Mermaid 狀態圖語法](https://mermaid.js.org/syntax/stateDiagram.html)

## 類圖和 ER 圖

類圖的類別區塊可列出屬性和方法，`"1" -- "*"` 表示一對多關聯。ER 圖用 `||--o{` 表示一筆對零到多筆，`PK` 和 `FK` 分別標記主鍵和外鍵。

```mermaid
classDiagram
    class Task {
        +String id
        +String state
    }
    class Attempt {
        +String id
        +String workerId
    }
    Task "1" -- "*" Attempt : records
```

```mermaid
erDiagram
    TASK ||--o{ ATTEMPT : records
    TASK {
        string id PK
    }
    ATTEMPT {
        string id PK
        string taskId FK
    }
```

[Mermaid 類圖語法](https://mermaid.js.org/syntax/classDiagram.html) · [Mermaid ER 圖語法](https://mermaid.js.org/syntax/entityRelationshipDiagram.html)

## 架構圖

`service ID(圖標)[名稱]` 宣告服務。`R`、`L`、`T`、`B` 指右、左、上、下的連線端。例子用 Mermaid 內建圖標，Archyne 畫布的額外圖標在其他渲染器可能要另行載入。

```mermaid
architecture-beta
    service plane(server)[Control Plane]
    service store(database)[Task Store]
    service reviewer(server)[Acceptance Worker]
    reviewer:R --> L:plane
    plane:R --> L:store
```

[Mermaid 架構圖語法](https://mermaid.js.org/syntax/architecture.html)

## 甘特圖和思維導圖

甘特圖的 `after prepare` 讓後一項在前一項結束後開始。思維導圖用縮排表示層級，同一層請保持相同縮排。

```mermaid
gantt
    title 驗收試跑
    dateFormat YYYY-MM-DD
    section 交付
    整理證據 :prepare, 2026-12-21, 2d
    核對報告 :review, after prepare, 1d
```

```mermaid
mindmap
    root((任務驗收))
        條件
            來源齊全
            數字吻合
        結果
            通過
            需要修正
```

[Mermaid 甘特圖語法](https://mermaid.js.org/syntax/gantt.html) · [Mermaid 思維導圖語法](https://mermaid.js.org/syntax/mindmap.html)

## 保留 Archyne 手動佈局

Archyne 會在拖動節點或調整連線後，將座標和轉折點寫成 Mermaid 圖塊內的備註。`graph:positions` 以節點 ID 為鍵，`graph:waypoints` 以 `起點ID>終點ID` 為鍵。日常可直接由畫布產生這些行；修改標題時保留原有節點 ID 和備註。

```mermaid
flowchart LR
    write["整理報告"] --> review["驗收"]
    %% graph:positions {"write":{"x":0,"y":0},"review":{"x":420,"y":220}}
    %% graph:waypoints {"write>review":[[230,40],[310,175]]}
```

一般 Mermaid 渲染器把 `%%` 行當作備註，自行排版。AIW-DE 對含手動佈局的圖使用 Archyne 預覽；如果預覽未能生成，可以從提示直接在 Archyne 開啟原圖。[Archyne 佈局格式](https://github.com/archyne/archyne/blob/v1.8.0-alpha.1/README.md#how-it-works)

完整語法見 [Mermaid 語法索引](https://mermaid.js.org/intro/syntax-reference)。可直接匯入 [編輯器示例](../templates/MARKDOWN-MERMAID-DEMO.md) 試畫布、手風琴和預覽。
