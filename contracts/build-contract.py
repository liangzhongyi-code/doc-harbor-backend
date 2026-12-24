"""依已核對的 Controller 與服務 DTO 產出 JSON 相容的 OpenAPI YAML。"""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent
S = {}
P = {}

def ref(name): return {'$ref': '#/components/schemas/' + name}
def string(maximum=None, **extra):
    result = {'type': 'string', **extra}
    if maximum is not None: result['maxLength'] = maximum
    return result
def nullable(schema): return {'anyOf': [schema, {'type': 'null'}]}
def array(item, **extra): return {'type': 'array', 'items': item, **extra}
def obj(properties, required=(), **extra): return {'type': 'object', 'properties': properties, 'required': list(required), **extra}
def schema(name, properties, required=(), **extra): S[name] = obj(properties, required, **extra); return ref(name)

ID = string(200, minLength=1, description='平台內部紀錄以 UUID 字串回傳。來源備份識別碼可為任意字串，匯入後重映射為新 UUID。')
SIGNAL_UUID = string(format='uuid', pattern='^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$', description='完整 UUID；接受大小寫並在驗證後正規化為小寫。')
NID = nullable(ID)
REV = {'type': 'integer', 'minimum': 1, 'format': 'int64'}
TIME = string(format='date-time')
BOOL = {'type': 'boolean'}
TEXT = nullable(string(32000))
IDS = array(ID, maxItems=500)
ACTOR = {'actorPersonId': NID, 'actorVerified': {'const': False}}
BASE = {'id': ID, 'kind': string(), 'revision': REV, 'state': {'type': 'string', 'enum': ['active', 'archived', 'trashed', 'purged']}, 'ownerProjectId': NID, 'parentId': NID, 'createdAt': TIME, 'updatedAt': TIME, 'deletedAt': TIME, 'previousState': string(), 'trashBatch': string()}
BASE_REQUIRED = ['id', 'kind', 'revision', 'state', 'ownerProjectId', 'parentId', 'createdAt', 'updatedAt']
def entity(name, properties, required=(), **extra): return schema(name, {**BASE, **properties}, BASE_REQUIRED + list(required), **extra)
def page(name, item, extra=None): return schema(name, {'items': array(ref(item)), 'total': {'type': 'integer', 'minimum': 0}, 'page': {'type': 'integer', 'minimum': 1}, 'pageSize': {'type': 'integer', 'minimum': 1, 'maximum': 100}, **(extra or {})}, ['items', 'total', 'page', 'pageSize'])

schema('Error', {'error': obj({'code': string(), 'message': string()}, ['code', 'message'], additionalProperties=False)}, ['error'], additionalProperties=False)
schema('FrameworkError', {'status': {'type': 'integer'}, 'error': string(), 'message': string(), 'path': string(), 'timestamp': string()}, description='未經業務例外處理器的框架錯誤。欄位依 Spring 回應而定；用戶端不可假設所有失敗都有 error.code。')
schema('Health', {'ready': BOOL}, ['ready'], additionalProperties=False)
schema('Liveness', {'live': BOOL}, ['live'], additionalProperties=False)
schema('DeploymentConfig', {'maxDocumentBytes': {'type': 'integer', 'minimum': 1, 'format': 'int64'}, 'maxAttachmentBytes': {'type': 'integer', 'minimum': 1, 'format': 'int64'}, 'allowedApiOrigins': array(string(format='uri'))}, ['maxDocumentBytes', 'maxAttachmentBytes', 'allowedApiOrigins'])
schema('Me', {'accessMode': {'const': 'open'}, 'actorVerified': {'const': False}, 'csrfToken': string(), 'config': ref('DeploymentConfig')}, ['accessMode', 'actorVerified', 'csrfToken', 'config'])
S['DeploymentConfig']['properties'].update({'maxImagePixels':{'type':'integer','minimum':1,'maximum':250000000},'maxConcurrentUploads':{'type':'integer','minimum':1,'maximum':64},'reservedFreeBytes':{'type':'integer','minimum':1,'format':'int64'}})
S['DeploymentConfig']['required'] += ['maxImagePixels','maxConcurrentUploads','reservedFreeBytes']
schema('RevisionInput', {'revision': REV}, ['revision'])
schema('ConfirmedRevisionInput', {'revision': REV, 'confirm': {'const': True}}, ['revision', 'confirm'])
entity('Record', {}, description='回收與還原回應保留原業務欄位；kind 決定原實體種類。不是任意業務寫入格式。')
entity('Project', {'name': string(200), 'description': string(5000), 'documentCount': {'type': 'integer'}, 'requirementCount': {'type': 'integer'}}, ['name', 'description'])
schema('ProjectCreate', {'name': string(150, minLength=1), 'description': string(5000)}, ['name'])
schema('ProjectPatch', {'revision': REV, 'name': string(200, minLength=1), 'description': string(5000), 'archived': BOOL}, ['revision'])
entity('Requirement', {'title': string(200), 'projectId': ID, 'description': string(5000), 'documents': array(ref('Document'), maxItems=100)}, ['title', 'projectId'])
schema('RequirementCreate', {'title': string(200, minLength=1), 'description': string(5000)}, ['title'])
schema('RequirementPatch', {'revision': REV, 'title': string(200, minLength=1), 'description': string(5000), 'archived': BOOL}, ['revision'])
entity('Document', {'title': string(200), 'type': string(100), 'scope': {'enum': ['project', 'requirement']}, 'projectId': NID, 'requirementId': NID, 'latestVersionId': NID, 'versions': array(ref('Version'), maxItems=100)}, ['title', 'type', 'scope', 'projectId', 'requirementId', 'latestVersionId'], description='projectId 與 requirementId 僅一者非 null。GET 單筆附最近最多 100 個版本；完整歷史使用 /documents/{id}/versions 分頁。')
schema('DocumentPatch', {'revision': REV, 'title': string(200, minLength=1), 'type': string(100, minLength=1), 'archived': BOOL}, ['revision'], description='需求文件不可單獨設定 archived；須由需求入口操作。')
MANUAL_REV = {'type': 'integer', 'minimum': 0, 'format': 'int64'}
MANUAL_ID = string(pattern='^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$')
manual_node_fields = {'id': MANUAL_ID, 'type': {'enum': ['manual', 'chapter', 'document']}, 'title': string(200, minLength=1), 'parentId': nullable(MANUAL_ID), 'documentId': nullable(MANUAL_ID), 'sortOrder': {'type': 'integer', 'minimum': 0}}
schema('ManualNodeInput', manual_node_fields, ['id', 'type', 'title', 'parentId', 'sortOrder'], description='手冊只可位於根層；章節及文件須位於手冊或章節下。document 節點須有 documentId，其餘種類不得帶非空 documentId。循環、跨專案、重複文件及超過16層由服務檢查。')
schema('ManualNode', {**manual_node_fields, 'available': BOOL}, ['id', 'type', 'title', 'parentId', 'sortOrder'], description='available 表示文件目前能否開啟；失效導航不會復活原文件。')
schema('ManualDocument', {'id': MANUAL_ID, 'title': string(), 'type': string(), 'latestVersionId': NID}, ['id', 'title'], description='完整有效的一般文件中繼資料，供未分類清單及掛入選擇使用；不含正文或秘密。')
schema('ManualLibrary', {'revision': MANUAL_REV, 'nodes': array(ref('ManualNode'), maxItems=5000), 'documents': array(ref('ManualDocument'))}, ['revision', 'nodes', 'documents'], description='專案手冊導航。未建立時revision=0且GET不寫入。舊一般文件無須搬移即可閱讀。')
schema('ManualLibraryInput', {'revision': MANUAL_REV, 'nodes': array(ref('ManualNodeInput'), maxItems=5000)}, ['revision', 'nodes'], description='完整有效樹的CAS儲存；不允許漏送既有有效節點以取代回收操作。既有節點的type與documentId不允許更換；更換文件須先回收原導航，再以新UUID掛入。')
schema('ManualRevisionInput', {'revision': MANUAL_REV}, ['revision'])
FORMAT = {'type': 'string', 'enum': ['html', 'text', 'markdown', 'richtext']}
MAP = {'type': 'object', 'additionalProperties': ID, 'description': '附件 token 到同專案附件 ID 的對應。重編與另存草稿時須保留；原件中 attachment:{token} 必須可解析。'}
entity('Version', {'documentId': ID, 'title': string(200), 'type': string(100), 'status': {'enum': ['draft', 'published']}, 'sourceFormat': FORMAT, 'sourceSchemaVersion': {'type': 'integer', 'enum': [0, 1]}, 'baseLatestVersionId': NID, 'number': {'type': 'integer', 'minimum': 1}, 'originalFilename': string(), 'summary': string(), 'hash': string(pattern='^[a-f0-9]{64}$'), 'bytes': {'type': 'integer', 'minimum': 0}, 'sourceAttachmentMap': MAP, 'publishedAt': TIME, 'restoredFromVersionId': ID, **ACTOR}, ['documentId', 'status', 'sourceFormat', 'sourceSchemaVersion', 'baseLatestVersionId', 'originalFilename', 'hash', 'bytes'], description='草稿尚無 number；發布時才取得連續版本號。此 DTO 不含解析內容，請另取 /content。', **{'not': {'anyOf': [{'required': ['storageKey']}, {'required': ['analysisKey']}]}})
schema('Warning', {'code': string(), 'message': string()}, ['code', 'message'], additionalProperties=False)
S['Version']['properties']['status']['enum'].append('failed')
S['Version']['description'] += '既有備份可保留failed歷史版本；只有draft能發布，failed不視為已發布。'
palette = ['#e6eaf0', '#96a0b0', '#5c8df6', '#e06c75', '#d6b86a', '#75b798']
align = {'enum': ['left', 'center', 'right', 'justify']}
schema('ReadingNode', {'type': {'enum': ['heading', 'paragraph', 'list', 'table', 'code', 'image', 'figure', 'blockquote', 'text']}, 'text': string(), 'id': string(), 'level': {'type': 'integer', 'minimum': 1, 'maximum': 6}, 'children': array(ref('ReadingNode')), 'ordered': BOOL, 'start': {'type': 'integer'}, 'reversed': BOOL, 'listType': string(), 'value': {'type': 'integer'}, 'rows': array(array(string())), 'headers': array(array(BOOL)), 'cells': array(array(array(ref('ReadingNode')))), 'cellAttrs': array(array(obj({'colspan': {'type': 'integer'}, 'rowspan': {'type': 'integer'}, 'colwidth': array({'type': 'integer'})}))), 'src': string(), 'alt': string(), 'attachmentId': ID, 'attachmentToken': string(), 'language': string(), 'html': string(description='已清理 SVG。前端可顯示相容性提示並切換隔離原貌，不可直接注入任意 HTML。'), 'textAlign': align, 'emphasis': {'enum': ['strong', 'em']}, 'marks': obj({'bold': BOOL, 'italic': BOOL, 'underline': BOOL, 'strike': BOOL, 'code': BOOL, 'color': string(), 'href': string()})}, ['type'])
schema('Analysis', {'sourceFormat': FORMAT, 'sanitizedHtml': string(), 'nodes': array(ref('ReadingNode')), 'headings': array(obj({'id': string(), 'text': string(), 'level': {'type': 'integer', 'minimum': 1, 'maximum': 6}}, ['id', 'text', 'level'])), 'warnings': array(ref('Warning')), 'complete': BOOL, 'text': string(), 'title': string(), 'attachmentTokens': array(string()), 'extractedLinks': array(obj({'href': string(), 'text': string()}, ['href', 'text']))}, ['sourceFormat', 'sanitizedHtml', 'nodes', 'headings', 'warnings', 'complete', 'text', 'title', 'attachmentTokens', 'extractedLinks'], description='GET /versions/{id}/content 直接回傳此物件，不額外包 document 或 version。')

# 富文字來源與閱讀節點是不同 schema，不能互換。
mark_variants = []
for kind in ['bold', 'italic', 'underline', 'strike', 'code']:
    mark_variants.append(obj({'type': {'const': kind}, 'attrs': obj({}, additionalProperties=False)}, ['type'], additionalProperties=False))
mark_variants += [obj({'type': {'const': 'textStyle'}, 'attrs': obj({'color': string(enum=palette)}, ['color'], additionalProperties=False)}, ['type', 'attrs'], additionalProperties=False), obj({'type': {'const': 'link'}, 'attrs': obj({'href': string(4096, pattern='^https://'), 'target': nullable({'enum': ['_blank', '_self']}), 'rel': nullable(string(pattern='^(?:noopener|noreferrer|nofollow| )*$')), 'class': {'type': 'null'}}, ['href'], additionalProperties=False)}, ['type', 'attrs'], additionalProperties=False)]
S['RichTextMark'] = {'oneOf': mark_variants, 'description': '同一文字節點中 mark.type 不可重複；外連只接受不含帳密的有效 HTTPS。'}
blocks = ['Paragraph', 'Heading', 'BulletList', 'OrderedList', 'Blockquote', 'CodeBlock', 'Table', 'Image', 'HorizontalRule']
def rich(name, kind, attrs=None, children=None, properties=None, required=()):
    fields = {'type': {'const': kind}, **(properties or {})}
    if attrs is not None: fields['attrs'] = attrs
    if children is not None: fields['content'] = array({'oneOf': [ref('Rich' + n) for n in children]})
    if kind != 'text': fields['marks'] = array(ref('RichTextMark'), maxItems=0)
    schema('Rich' + name, fields, ['type', *required], additionalProperties=False)
empty_attrs = obj({}, additionalProperties=False)
rich('Document', 'doc', empty_attrs, blocks)
rich('Paragraph', 'paragraph', obj({'textAlign': nullable(align)}, additionalProperties=False), ['Text', 'HardBreak', 'Image'])
rich('Heading', 'heading', obj({'level': {'type': 'integer', 'minimum': 1, 'maximum': 6}, 'textAlign': nullable(align)}, additionalProperties=False), ['Text', 'HardBreak', 'Image'])
rich('Text', 'text', empty_attrs, properties={'text': string(minLength=1), 'marks': array(ref('RichTextMark'))}, required=['text'])
rich('BulletList', 'bulletList', empty_attrs, ['ListItem'])
rich('OrderedList', 'orderedList', obj({'start': {'type': 'integer', 'minimum': 1, 'maximum': 1000000}, 'type': nullable({'enum': ['1', 'a', 'A', 'i', 'I']})}, additionalProperties=False), ['ListItem'])
rich('ListItem', 'listItem', empty_attrs, blocks)
rich('Blockquote', 'blockquote', empty_attrs, blocks)
rich('CodeBlock', 'codeBlock', obj({'language': nullable(string(64, pattern='^[A-Za-z0-9_+.-]*$'))}, additionalProperties=False), ['Text'])
rich('HardBreak', 'hardBreak', empty_attrs)
rich('HorizontalRule', 'horizontalRule', empty_attrs)
rich('Image', 'image', obj({'src': string(150, pattern='^attachment:[A-Za-z0-9_-]{1,128}$'), 'attachmentId': string(128, pattern='^[A-Za-z0-9_-]{1,128}$'), 'alt': nullable(string(1024)), 'title': nullable(string(1024))}, ['src', 'attachmentId'], additionalProperties=False), required=['attrs'])
rich('Table', 'table', empty_attrs, ['TableRow'])
rich('TableRow', 'tableRow', empty_attrs, ['TableCell', 'TableHeader'])
for name, kind in [('TableCell', 'tableCell'), ('TableHeader', 'tableHeader')]:
    rich(name, kind, obj({'colspan': {'type': 'integer', 'minimum': 1, 'maximum': 100}, 'rowspan': {'type': 'integer', 'minimum': 1, 'maximum': 100}, 'colwidth': nullable(array({'type': 'integer', 'minimum': 1, 'maximum': 10000}, maxItems=100))}, additionalProperties=False), blocks)
S['RichDocument']['description'] = '富文字根節點。最多 20,000 節點、深度 32；圖片 src token 與 attachmentId 必須相同；colwidth 長度必須等於 colspan。未知節點或屬性回 422。'
schema('PageInput', {'title': string(200, minLength=1), 'type': string(100, minLength=1, default='一般文件'), 'documentId': NID, 'content': ref('RichDocument'), 'sourceSchemaVersion': {'const': 1, 'default': 1}, 'baseLatestVersionId': NID, 'sourceAttachmentMap': MAP, 'summary': string(), 'projectId': NID, 'requirementId': NID}, ['title', 'content', 'baseLatestVersionId'], description='content 是直接的 doc JSON，不是 {schemaVersion,document} 包裝。服務端會封裝儲存格式。documentId 不提供則新增文件；提供時必須屬於 URL 指定父層。若提供 projectId／requirementId，兩者僅一者非空且須符合 URL。')
schema('DocumentUpload', {'file': string(format='binary'), 'title': string(200, minLength=1), 'type': string(100, default='一般文件'), 'documentId': string(), 'baseLatestVersionId': string(description='新文件使用空字串或字面 null；更新時使用目前編輯基底的已發布版本 ID。這是 multipart 字串欄位。'), 'summary': string()}, ['file', 'title', 'baseLatestVersionId'], description='只接受 .html/.htm/.txt/.md/.markdown；宣告 MIME 須為 text/* 或 application/octet-stream。有效容量來自 /api/me，不使用 JSON 上傳。')
schema('Draft', {'document': ref('Document'), 'version': ref('Version'), 'analysis': ref('Analysis')}, ['document', 'version', 'analysis'])
schema('Editable', {'content': ref('RichDocument'), 'sourceSchemaVersion': {'const': 1}, 'baseLatestVersionId': NID, 'warnings': array(ref('Warning')), 'sourceAttachmentMap': MAP}, ['content', 'sourceSchemaVersion', 'baseLatestVersionId', 'warnings', 'sourceAttachmentMap'], description='僅 richtext、text、markdown 可編輯；HTML 回 422。重編舊版本時保留回傳基底，不能靜默改成最新版本。')
schema('PublishInput', {'expectedLatestVersionId': NID, 'confirmWarnings': BOOL}, ['expectedLatestVersionId'], description='版本原始 baseLatestVersionId、expectedLatestVersionId、文件目前 latestVersionId 必須三者相同。警告非空須 confirmWarnings=true。')
schema('RestoreVersionInput', {'versionId': ID, 'expectedLatestVersionId': NID}, ['versionId', 'expectedLatestVersionId'], description='只接受同文件的已發布版本；建立新的發布版本，不覆寫歷史版本。')
entity('Attachment', {'token': string(), 'projectId': NID, 'ownerKind': {'const':'issue'}, 'ownerId': ID, 'mime': {'enum': ['image/png', 'image/jpeg', 'image/gif']}, 'filename': string(), 'width': {'type': 'integer', 'minimum': 1}, 'height': {'type': 'integer', 'minimum': 1}, 'bytes': {'type': 'integer'}, 'hash': string(), 'purpose': {'enum': ['richtext', 'screenshot']}}, ['token', 'projectId', 'mime', 'filename', 'width', 'height', 'bytes', 'hash', 'purpose'])
schema('IssueAttachmentUpload', {'file': string(format='binary'), 'purpose': {'const':'screenshot', 'default':'screenshot'}}, ['file'], description='只接受既有有效問題單；固定以 screenshot 驗證 PNG、JPEG、WebP，不接受 GIF。附件限該問題單引用；上傳不會修改問題的 revision 或 attachmentIds，必須另外 PATCH 問題保存引用。')
schema('AttachmentUpload', {'file': string(format='binary'), 'purpose': {'enum': ['richtext', 'screenshot'], 'default': 'richtext'}}, ['file'], description='PNG、JPEG、WebP；richtext 另接受 GIF，screenshot 不接受 GIF。實際格式、MIME、像素、影格及容量須通過解碼；WebP 重編碼為 PNG。不抓取外部圖片網址。')
entity('Person', {'name': string(200), 'active': BOOL}, ['name', 'active'])
schema('PersonCreate', {'name': string(100, minLength=1)}, ['name'])
schema('PersonPatch', {'revision': REV, 'name': string(200, minLength=1), 'active': BOOL}, ['revision'])
entity('Comment', {'versionId': ID, 'body': string(10000), 'quote': string(4000), 'replyTo': NID, 'resolved': BOOL, 'decision': BOOL, 'authorName': string(), **ACTOR}, ['versionId', 'body', 'quote', 'replyTo', 'resolved', 'decision', 'authorName'])
S['Comment']['properties']['quote']=string(10000)
S['Comment']['description']='新留言引用上限4000字；舊v1備份的歷史引用可保留至10000字。'
schema('CommentCreate', {'body': string(10000, minLength=1), 'quote': string(4000), 'replyTo': NID}, ['body'])
schema('CommentPatch', {'revision': REV, 'body': string(10000, minLength=1), 'resolved': BOOL, 'decision': BOOL}, ['revision'])
entity('Link', {'name': string(150), 'url': string(2048, pattern='^https://'), 'description': string(), 'sort': {'type': 'integer'}, 'projectId': NID, 'requirementId': NID}, ['name', 'url', 'description', 'sort'])
S['Link']['properties']['sort']={'type':'number','description':'既有v1備份可保留有限小數排序；新寫入介面使用整數。'}
schema('LinkCreate', {'name': string(150, minLength=1), 'url': string(2048, pattern='^https://'), 'description': string(), 'sort': {'type': 'integer'}}, ['name', 'url'])
schema('LinkPatch', {'revision': REV, **S['LinkCreate']['properties']}, ['revision'])
WORKSPACE_UUID = string(format='uuid', pattern='^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$', description='完整 UUID；輸入接受大小寫並正規化為小寫，入口識別碼在同一專案集合中保持穩定。')
CANONICAL_WORKSPACE_UUID = string(format='uuid', pattern='^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$')
workspace_entry = {'id': WORKSPACE_UUID, 'label': string(120, minLength=1), 'url': string(2048, pattern='^https://'), 'enabled': {**BOOL, 'default': True}}
schema('WorkspaceEntryInput', workspace_entry, ['id', 'label', 'url'], description='名稱先去除首尾空白，名稱不分大小寫且 UUID 正規化後均不可重複。每筆 URL（含停用入口）皆須通過部署允許來源及秘密參數驗證。enabled 缺省為 true，只接受布林值。')
schema('ApiWorkspaceEntry', {**workspace_entry, 'id': CANONICAL_WORKSPACE_UUID}, ['id', 'label', 'url', 'enabled'])
entity('ApiWorkspace', {'configured': {'const': True}, 'url': string(2048, pattern='^https://'), 'label': string(120, minLength=1), 'entries': array(ref('ApiWorkspaceEntry'), minItems=1, maxItems=32), 'defaultEntryId': CANONICAL_WORKSPACE_UUID}, ['configured', 'url', 'label', 'entries', 'defaultEntryId'], description='同專案仍只有一筆工作區設定；url／label 永遠投影預設啟用入口。舊單入口資料只在讀取回應補成穩定單筆 entries，不寫入資料庫。')
schema('UnconfiguredWorkspace', {'configured': {'const': False}}, ['configured'], additionalProperties=False)
S['WorkspaceResult'] = {'oneOf': [ref('ApiWorkspace'), ref('UnconfiguredWorkspace')]}
schema('WorkspaceInput', {'url': string(2048, pattern='^https://'), 'label': string(120, minLength=1, default='ApiFlow'), 'revision': REV, 'entries': array(ref('WorkspaceEntryInput'), minItems=1, maxItems=32), 'defaultEntryId': WORKSPACE_UUID}, description='POST 與 PATCH 以同一工作區 revision 做 CAS；更新必帶 revision。新格式提供完整 entries，必須保留所有既有 ID，移除改用 enabled=false；至少一筆啟用，defaultEntryId 必須指向啟用入口。省略預設時沿用原預設，新建時採第一筆（該筆須啟用）。若同時提供頂層 url／label，須與預設入口一致。舊格式 url／label 只修改原預設入口，保留其他入口與停用狀態。所有 URL 皆須在部署 HTTPS 來源允許清單，不能含帳密或 Token；回收仍以整筆工作區進行。', anyOf=[{'required':['entries']},{'required':['url'],'not':{'required':['entries']}}])

# 合作資料沿用相同實體與分頁封套；每個寫入 schema 仍保留個別欄位。
report = {'personId': ID, 'date': string(format='date'), 'completed': TEXT, 'nextPlan': TEXT, 'blockers': TEXT, 'status': {'enum': ['draft', 'submitted']}, 'projectIds': IDS, 'attachmentIds': IDS}
environment = {'projectId': ID, 'name': string(200, minLength=1), 'url': nullable(string(pattern='^https?://')), 'purpose': TEXT, 'ownerPersonId': NID, 'notes': TEXT, 'credentialIds': IDS}
release = {'projectId': ID, 'version': string(80, minLength=1), 'releasedAt': string(format='date'), 'title': nullable(string(200)), 'changes': string(32000, minLength=1), 'operatorId': NID, 'status': {'enum': ['released', 'rolled_back']}}
duty = {'projectId': NID, 'personId': ID, 'startAt': TIME, 'endAt': TIME, 'scope': TEXT, 'notes': TEXT}
delegation = {**duty, 'delegatePersonId': ID, 'status': {'enum': ['pending', 'accepted', 'rejected']}}
delegation.pop('notes')
issue = {'projectId': NID, 'title': string(300, minLength=1), 'description': TEXT, 'occurredAt': nullable(TIME), 'steps': TEXT, 'expected': TEXT, 'actual': TEXT, 'priority': TEXT, 'status': {'enum': ['open', 'in_progress', 'verification', 'closed']}, 'assigneeId': NID, 'sourcePath': TEXT, 'attachmentIds': IDS}
TEAM = [('reports', 'Report', report, ['personId', 'date']), ('environments', 'Environment', environment, ['projectId', 'name']), ('releases', 'Release', release, ['projectId', 'version', 'releasedAt', 'changes']), ('duties', 'Duty', duty, ['personId', 'startAt', 'endAt']), ('delegations', 'Delegation', delegation, ['personId', 'delegatePersonId', 'startAt', 'endAt']), ('issues', 'Issue', issue, ['title'])]
for collection, name, fields, required in TEAM:
    response = {**fields, **ACTOR}
    if name in ['Duty', 'Environment']: response['status'] = string()
    entity(name, response, [k for k in required if k != 'projectId'])
    schema(name + 'Create', fields, required, description='未提供欄位採服務端預設。免登入；人員僅分類。人員須有效，專案及關聯資料須符合目前狀態。')
    patch_fields = {key: value for key, value in fields.items() if key != 'projectId'}
    schema(name + 'Patch', {'revision': REV, **patch_fields}, ['revision'], description='省略欄位保留原值。projectId 於建立後不可更換。')
for name, retired in [('Report', ['taskIds','mergedEventIds']), ('Issue', ['taskId'])]:
    S[name]['not'] = {'anyOf':[{'required':[field]} for field in retired]}
for _, name, _, _ in TEAM:
    for suffix in ['Create', 'Patch']:
        S[name+suffix]['not'] = {'anyOf':[{'required':[field]} for field in ['taskId','taskIds','mergedEventIds']]}
S['ReportCreate']['description'] += 'Asia/Taipei 同一 personId/date 僅一筆有效主紀錄；預設 draft。圖片須屬於 projectIds 其中一個專案。日報由人員手動填寫，taskIds／mergedEventIds 為已移除欄位，不接受新增或修訂。'
S['DutyCreate']['description'] += '開始包含、結束不包含；傳入具時區時間並保存 UTC。開始必須早於結束；同範圍重疊回 409。'
S['DelegationCreate']['description'] += '預設 pending；不得自我代理、有效代理重疊或循環。接受僅記錄未驗證的自選操作。'
S['IssueCreate']['description'] += '建立時狀態固定 open；更新至 closed 前必須先是 verification。sourcePath 去除 query 與 fragment。taskId 已移除，不接受新增或修訂。'
S['ReleaseCreate']['description'] += '各專案獨立記錄正式站發版版本號、更新日期與更新內容；預設狀態為 released。'
leave_fields = {'personId': CANONICAL_WORKSPACE_UUID, 'delegatePersonId': CANONICAL_WORKSPACE_UUID, 'allDay': BOOL, 'startAt': TIME, 'endAt': TIME}
entity('Leave', {**leave_fields, 'status': {'enum':['submitted','cancelled']}, 'delegationId': CANONICAL_WORKSPACE_UUID, 'notifyStatus': {'enum':['none','waiting_config','pending','running','accepted','pending_attention']}, **ACTOR}, list(leave_fields)+['status','delegationId','notifyStatus'], description='獨立請假單，不收集原因、不代表主管核准或已驗證本人；時間為[startAt,endAt)，全天兩端須為台北午夜。取消／回收與代理及通知同步；notifyStatus只表示交給機器人狀態，不代表Matrix已貼群。')
schema('LeaveCreate', leave_fields, list(leave_fields), additionalProperties=False, description='送出同交易產生假單、連動代理與通知。全天結束日包含：用最後一天翌日台北00:00作endAt；必須早於endAt且人員不同。')
schema('LeavePatch', {'revision':REV, **leave_fields}, ['revision', *leave_fields], additionalProperties=False, description='修改有效已送出假單。取消假單不可直接編輯；實質修改同步代理及更正通知，revision衝突回409。')
S['Delegation']['properties'].update({'leaveId': CANONICAL_WORKSPACE_UUID, 'source':string(), 'leaveStatus':{'enum':['submitted','cancelled']}})
schema('LeaveNotificationSnapshot', {'leaveId':SIGNAL_UUID,'revision':REV,'personName':string(200,minLength=1),'delegateName':string(200,minLength=1),'allDay':BOOL,'startAt':TIME,'endAt':TIME,'status':{'enum':['submitted','cancelled']}}, ['leaveId','revision','personName','delegateName','allDay','startAt','endAt','status'], additionalProperties=False)
schema('LeaveNotificationEvent', {'schemaVersion':{'const':1},'sourceInstanceId':SIGNAL_UUID,'eventId':SIGNAL_UUID,'eventType':{'enum':['leave.created','leave.updated','leave.cancelled','leave.restored','leave.daily']},'occurredAt':TIME,'leave':ref('LeaveNotificationSnapshot'),'date':string(format='date'),'entries':array(ref('LeaveNotificationSnapshot'),maxItems=20),'part':{'type':'integer','minimum':1},'parts':{'type':'integer','minimum':1}}, ['schemaVersion','sourceInstanceId','eventId','eventType','occurredAt'], additionalProperties=False, allOf=[{'if':{'properties':{'eventType':{'const':'leave.daily'}}},'then':{'required':['date','entries','part','parts']},'else':{'required':['leave']}}], description='DocHarbor交易外送至Rust窄用途請假接收端，不是本站接收路由；接收者根據eventType選公告群或摘要群，payload不得指定room。相同eventId內容不變；全天endAt採最後日翌日00。')
schema('LeaveNotificationReceipt', {'accepted':{'const':True},'eventId':SIGNAL_UUID,'duplicate':BOOL,'ignoredOlderRevision':BOOL}, ['accepted','eventId'], additionalProperties=True, description='僅表示機器人已持久接收，不等於Matrix送達。')
schema('CurrentContact', {'sourceKind': {'enum':['duty','delegation']}, 'id':ID, 'projectId':NID, 'scope':string(), 'personId':ID, 'contactPersonId':NID, 'dutyId':NID, 'delegationId':NID, 'needsReassignment':BOOL}, ['sourceKind','id','projectId','scope','personId','contactPersonId','dutyId','delegationId','needsReassignment'])
schema('CurrentContacts', {'at':TIME,'items':array(ref('CurrentContact'))}, ['at','items'], description='依目前時間 [startAt,endAt) 與嚴格相同專案、scope 的已接受代理計算；停用代理鏈不猜測聯絡人，僅標示需改派。不改寫原值班人。')
schema('HistoryEntry', {'id': ID, 'actorPersonId': NID, 'actorVerified': {'const': False}, 'action': string(), 'createdAt': string(), 'snapshot': ref('Record')}, ['id', 'actorPersonId', 'actorVerified', 'action', 'createdAt', 'snapshot'])
schema('History', {'items': array(ref('HistoryEntry'), maxItems=200)}, ['items'], description='最近 200 筆修訂，依時間遞減；此端點不接受分頁參數，也不回 total/page/pageSize。')

credential = {'projectId': ID, 'name': string(200, minLength=1), 'role': nullable(string(200)), 'environmentId': NID, 'purpose': nullable(string(2000)), 'ownerPersonId': NID, 'loginUrl': nullable(string(2000, pattern='^https?://')), 'active': BOOL}
entity('Credential', credential, ['projectId', 'name', 'active'], description='僅公開中繼資料；account、password、notes 皆不回傳。', **{'not': {'anyOf': [{'required': [key]} for key in ['account', 'password', 'notes', 'ciphertext', 'nonce']]}})
secret = {key: string(16000, writeOnly=True, description='可為空字串，不接受 null。省略則保留既有秘密值。') for key in ['account', 'password', 'notes']}
schema('CredentialCreate', {**credential, **secret}, ['projectId', 'name'], description='須配置本機加密金鑰。秘密與公開中繼資料分開儲存；預設 active=true。')
schema('CredentialPatch', {'revision': REV, **{k:v for k,v in credential.items() if k!='projectId'}, **secret}, ['revision'], description='由停用轉啟用必須使用 enable；一般 PATCH 不可直接設 active=true 恢復停用帳密。')
schema('CredentialSecret', {key: string(16000) for key in secret}, description='僅明確 reveal 回應；欄位可能未曾設定而省略。Cache-Control: no-store, private；不進冪等回應快取，每次揭露另寫不含秘密的稽核事件。', additionalProperties=False)

schema('AIReviewPreviewInput', {'versionId': ID}, ['versionId'])
schema('AIReviewPreview', {'versionId': ID, 'projectId': ID, 'providerConfigured': BOOL, 'endpoint': string(), 'model': string(), 'redactedText': string(), 'sourceHash': string(pattern='^[a-f0-9]{64}$'), 'warnings': array(string()), 'canSubmit': BOOL}, ['versionId', 'projectId', 'providerConfigured', 'endpoint', 'model', 'redactedText', 'sourceHash', 'warnings', 'canSubmit'], description='warnings 是字串清單。僅文件快照；疑似秘密阻擋送審，canSubmit=false。sourceHash 包含內容與供應商目的地設定，確認後再次比對。')
schema('AIReviewCreate', {'versionId': ID, 'sourceHash': string(pattern='^[a-f0-9]{64}$'), 'confirm': {'const': True}}, ['versionId', 'sourceHash', 'confirm'])
entity('AIReview', {**S['AIReviewPreview']['properties'], 'status': {'enum': ['queued', 'running', 'completed', 'cancelled', 'needs_confirmation']}, 'attempt': {'type': 'integer'}, 'startedAt': TIME, 'completedAt': TIME, 'failure': string(), 'suggestions': array(obj({'title': string(), 'description': string()}, ['title', 'description']), maxItems=50), **ACTOR}, ['versionId', 'projectId', 'sourceHash', 'status'], description='needs_confirmation 代表結果不確定，不會自動重試；重新送審可能再次計費。結果只對應原版本，不是驗收通過。')

schema('IncidentInput', {'sourceInstanceId': SIGNAL_UUID, 'incidentId': SIGNAL_UUID, 'sourceRevision': REV, 'target': string(200, minLength=1), 'projectKey': string(200), 'monitorState': {'enum': ['open', 'recovered']}, 'summary': string(4000, minLength=1), 'occurredAt': TIME, 'recoveredAt': TIME}, ['sourceInstanceId', 'incidentId', 'sourceRevision', 'target', 'monitorState', 'summary'], additionalProperties=False, description='只收 SignalHarbor 去敏 incident；不接受任意事件、URL、命令或原始 log。projectKey 僅透過部署映射，不接受直接指定 projectId。')
schema('IncidentResult', {'id': ID, 'sourceRevision': REV, 'state': {'enum': ['active', 'archived', 'trashed', 'purged']}, 'ignoredOlderRevision': BOOL}, ['id', 'sourceRevision', 'state', 'ignoredOlderRevision'], description='同來源版本同內容回原狀態，較舊版本不倒退；回收或已清除來源保留墓碑，不因重送復活。')
S['Issue']['properties'].update({'source': string(), 'sourceInstanceId': SIGNAL_UUID, 'incidentId': SIGNAL_UUID, 'sourceRevision': REV, 'target': string(), 'projectKey': string(), 'monitorState': {'enum': ['open', 'recovered']}, 'monitorSummary': string(), 'recoveredAt': TIME, 'mappingRequired': BOOL, 'syncStatus': string()})
schema('Purged', {'id': ID, 'state': {'const': 'purged'}}, ['id', 'state'])

for name in ['Project','Requirement','Document','Version','Person','Comment','Link','Record','Report','Environment','Release','Duty','Delegation','Issue','Leave']:
    page(name+'Page', name)
page('CredentialPage', 'Credential', {'configured': BOOL})
schema('ReportDay', {'date': string(format='date'), 'reportCount': {'type': 'integer', 'minimum': 1}}, ['date', 'reportCount'], additionalProperties=False, description='一個有有效回報的日期及符合目前篩選的回報筆數；不是可直接編輯的日報實體。')
page('ReportDayPage', 'ReportDay')
S['ReportDayPage']['description']='items 依日期由新到舊；total 為符合篩選的日期數，pageSize 為日期數，不是日報筆數。'
S['CredentialPage']['required'].append('configured')

ERRORS = {
    '400': '框架層缺少參數、multipart part 或型別轉換失敗。',
    '401': '專用服務 Bearer 認證失敗。',
    '403': 'Host／Origin 不在部署允許清單，或 CSRF 不符。',
    '404': '資料、父層或儲存物件不存在，或目前狀態不允許存取。',
    '409': 'revision、發布基底、唯一值、狀態或冪等內容衝突。保留輸入，重新載入與比對。',
    '413': '檔案、解析節點、圖片像素或影格超過有效限制。',
    '415': '請求 Content-Type 不支援。',
    '422': '欄位、富文字、檔案、關聯或確認條件無效。',
    '429': '解析器、圖片解碼器或 AI 佇列忙碌。',
    '503': '資料庫、衍生內容、金鑰或供應商設定暫時不可用。資料庫錯誤附 Retry-After: 1。',
    '507': '私有儲存空間不足或檔案寫入失敗。'
}
responses = {}
for code, description in ERRORS.items():
    responses['Error'+code] = {'description': description, 'content': {'application/json': {'schema': ref('FrameworkError') if code in ['400','415'] else ref('Error')}}}
    if code == '503': responses['Error'+code]['headers'] = {'Retry-After': {'schema': string(), 'description': '資料庫暫時不可用時為 1 秒；其他 503 可不提供。'}}

def header(name, required=True, description='', format=None): return {'name':name, 'in':'header', 'required':required, 'description':description, 'schema':string(format=format) if format else string()}
ORIGIN = header('Origin', description='必須等於部署 PUBLIC_ORIGIN；瀏覽器自動附加。')
CSRF = header('X-CSRF-Token', description='由 GET /api/me 取得，服務重啟後須重新讀取。')
CLIENT = header('X-Client-Id', description='完整 UUID；接受大小寫並先正規化為小寫，作為穩定瀏覽器客戶端識別。')
CLIENT['schema'] = dict(SIGNAL_UUID)
KEY = header('Idempotency-Key', description='完整 UUID；接受大小寫並先正規化為小寫。同操作重試沿用，更換內容或自選操作者須使用新鍵。')
KEY['schema'] = dict(SIGNAL_UUID)
# 與 Java String.isBlank() 一致；空白人員識別碼視為未選人員，不是空 UUID。
BLANK_ACTOR = string(pattern=r'^[\t\n\v\f\r\u001c-\u0020\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]*$')
BODY_ACTOR = {'anyOf': [dict(SIGNAL_UUID), BLANK_ACTOR, {'type': 'null'}], 'description': '選填自選人員；非空值為完整 UUID，大小寫先正規化。空字串／空白／null 視為未選人員；不證明本人。'}
ACTOR_HEADER = header('X-Actor-Person-Id', False, '選填、有效名冊人員 UUID；接受大小寫並先正規化為小寫，空白視為未選人員。自選且未驗證，不是授權資訊。')
ACTOR_HEADER['schema'] = {'anyOf': [dict(SIGNAL_UUID), BLANK_ACTOR]}
def query(name, shape=None, default=None, description=''):
    shape = dict(shape or string())
    if default is not None: shape['default'] = default
    return {'name':name,'in':'query','required':False,'schema':shape,'description':description}
def pagination(default=25): return [query('page',{'type':'integer'},1,'小於 1 會調整為 1。'),query('pageSize',{'type':'integer'},default,'服務端限制 1–100；超出範圍會調整。')]
STATE = query('state',{'enum':['active','archived']},'active')
backup_state={'enum':['active','archived']}
backup_common={'id':ID,'state':backup_state,'createdAt':TIME,'updatedAt':TIME}
schema('BackupProject',{**backup_common,'name':string(150,minLength=1),'description':string(5000)},['id','name'])
schema('BackupRequirement',{**backup_common,'projectId':ID,'title':string(200,minLength=1),'description':string(5000)},['id','projectId','title'])
schema('BackupDocument',{**backup_common,'projectId':NID,'requirementId':NID,'scope':{'enum':['project','requirement']},'title':string(200,minLength=1),'type':string(100,minLength=1),'latestVersionId':NID},['id','title','type','scope'])
schema('BackupVersion',{**backup_common,'documentId':ID,'status':{'enum':['draft','published','failed']},'sourceFormat':FORMAT,'sourceSchemaVersion':{'enum':[0,1]},'number':{'type':'integer','minimum':1},'baseLatestVersionId':NID,'originalFilename':string(512),'hash':string(pattern='^[a-f0-9]{64}$'),'sourceAttachmentMap':MAP},['id','documentId','status','sourceFormat','sourceSchemaVersion','originalFilename','hash'])
schema('BackupComment',{**backup_common,'versionId':ID,'body':string(10000,minLength=1),'quote':string(10000),'authorName':string(512),'replyTo':NID,'resolved':BOOL,'decision':BOOL},['id','versionId','body'],description='舊備份引用最多10000字；新網站新增引用仍限制4000字。來源作者只作未驗證顯示。')
schema('BackupLink',{**backup_common,'projectId':NID,'requirementId':NID,'name':string(150,minLength=1),'url':string(2048),'description':string(2000),'sort':{'type':'number'}},['id','name','url'])
schema('BackupAttachment',{**backup_common,'mime':{'enum':['image/png','image/jpeg','image/gif','image/webp']},'filename':string(),'hash':string(pattern='^[a-f0-9]{64}$'),'bytes':{'type':'integer','minimum':0},'width':{'type':'integer','minimum':1},'height':{'type':'integer','minimum':1}},['id','mime','hash'])
schema('BackupOriginal',{'versionId':ID,'hash':string(pattern='^[a-f0-9]{64}$'),'base64':string()},['versionId','hash','base64'])
schema('BackupImageFile',{'attachmentId':ID,'hash':string(pattern='^[a-f0-9]{64}$'),'base64':string()},['attachmentId','hash','base64'])
backup_fields={'schemaVersion':{'const':2},'backupKind':{'const':'docharbor-project-documents'},'exportedAt':TIME,'project':ref('BackupProject'),'requirements':array(ref('BackupRequirement')),'documents':array(ref('BackupDocument')),'versions':array(ref('BackupVersion')),'comments':array(ref('BackupComment')),'links':array(ref('BackupLink')),'attachments':array(ref('BackupAttachment')),'originals':array(ref('BackupOriginal')),'attachmentFiles':array(ref('BackupImageFile')),'excludedKinds':array(string()),'manifestHash':string(pattern='^[a-f0-9]{64}$')}
schema('ProjectBackupV2',backup_fields,list(backup_fields),description='有界專案文件JSON，保留原件hash，排除API工作台、協作、秘密、稽核及回收桶。圖與原件校驗、來源範圍、版本及回覆關聯另由服務驗證。')
legacy_fields={**backup_fields,'schemaVersion':{'const':1},'documents':array(obj({'id':ID,'requirementId':ID,'title':string(),'type':string(),'scope':string(),'latestVersionId':NID},['id','requirementId','title','type'])),'versions':array(obj({'id':ID,'documentId':ID,'status':{'enum':['draft','published','failed']},'number':{'type':'integer','minimum':1},'originalFilename':string(),'hash':string(pattern='^[a-f0-9]{64}$')},['id','documentId','status','originalFilename','hash']))}
legacy_fields.pop('backupKind');legacy_fields.pop('attachments');legacy_fields.pop('attachmentFiles');legacy_fields.pop('excludedKinds')
schema('ProjectBackupV1',legacy_fields,['schemaVersion','project','requirements','documents','versions','comments','links','originals','manifestHash'])
schema('BackupImportInput',{'manifest':{'oneOf':[ref('ProjectBackupV1'),ref('ProjectBackupV2')]}},['manifest'],description='JSON請求包裝的額外上限4096bytes；manifest本身受maxBytes限制。成功重送先取原結果，不再寫原件。')
schema('BackupImportResult',{'id':ID,'projectId':ID,'idMap':{'type':'object','additionalProperties':ID},'counts':{'type':'object','additionalProperties':{'type':'integer','minimum':0}},'excludedKinds':array(string()),'actorVerified':{'const':False}},['projectId','idMap','counts','excludedKinds','actorVerified'])
schema('BackupConfig',{'maxBytes':{'type':'integer','minimum':1,'maximum':536870912},'maxOriginalBytes':{'type':'integer','minimum':1},'maxEntries':{'type':'integer','minimum':1,'maximum':100000},'excludedKinds':array(string())},['maxBytes','maxOriginalBytes','maxEntries','excludedKinds'])

def op(route, method, summary, result, request=None, params=(), description='', errors=(), mutation=None, mime='application/json', result_mime='application/json', body_required=True):
    method=method.lower(); mutation = method not in ['get','head','options'] if mutation is None else mutation
    parameters=[{'name':name,'in':'path','required':True,'schema':ID} for name in __import__('re').findall(r'\{([^}]+)\}',route)]+list(params)
    if mutation: parameters += [ORIGIN, CSRF, CLIENT, KEY, ACTOR_HEADER]
    schema_result = ref(result) if isinstance(result,str) else result
    operation={'operationId':method+'_'+__import__('re').sub(r'[^A-Za-z0-9]+','_',route).strip('_'),'summary':summary,'parameters':parameters,'responses':{'200':{'description':'成功；實體直接回傳，不另包 data。','headers':{'Cache-Control':{'schema':{'const':'no-store'}}},'content':{result_mime:{'schema':schema_result}}}},'x-controller-verified':True}
    if description: operation['description']=description
    for code in set(['403','422','503','400']+(['404'] if '{' in route else [])+(['409'] if mutation else [])+list(errors)):
        operation['responses'][code]={'$ref':'#/components/responses/Error'+code}
    operation['responses']['default']={'description':'其他未處理的框架錯誤；不得當成成功。','content':{'application/json':{'schema':{'anyOf':[ref('Error'),ref('FrameworkError')]}}}}
    if request is not None:
        if mutation and mime == 'application/json' and isinstance(request,str) and S[request].get('type') == 'object':
            S[request]['properties']['actorPersonId'] = BODY_ACTOR
        operation['requestBody']={'required':body_required,'content':{mime:{'schema':ref(request) if isinstance(request,str) else request}}}
        operation['responses']['415']={'$ref':'#/components/responses/Error415'}
    if mutation: operation['x-idempotency']='正規化小寫的 clientId + key；action、body 與自選操作者雜湊相同才回原成功結果。'
    P.setdefault(route,{})[method]=operation
    return operation

health=op('/health','get','檢查資料庫遷移與私有儲存可用性','Health');health['responses']={'200':health['responses']['200'],'503':{'description':'尚未就緒。','content':{'application/json':{'schema':ref('Health')}}}};health['description']='免 Host／Origin 檢查，僅提供 ready；不是深度外部依賴探測。'
live=op('/api/health/live','get','檢查程序存活','Liveness');live['responses']={'200':live['responses']['200']};live['description']='免Host／Origin檢查，不依賴DB、磁碟或外部整合。'
ready=op('/api/health/ready','get','檢查Flyway版本與checksum、必要業務表及實際磁碟寫入','Health');ready['responses']=health['responses'];ready['description']='與/health相容；未就緒回503。AI與Matrix不列為核心依賴。'
op('/api/backup-config','get','讀取專案文件備份容量與排除範圍','BackupConfig')
op('/api/projects/{id}/export','get','匯出有界專案文件JSON','ProjectBackupV2',errors=['413','507'])
op('/api/import-backup','post','驗證v1或v2文件備份並以新ID建立專案','BackupImportResult','BackupImportInput',errors=['413','429','507'])
op('/api/me','get','取得免登入模式、CSRF 與有效部署容量','Me')
op('/api/projects','get','分頁列出專案','ProjectPage',params=pagination()+[query('q'),STATE])
op('/api/projects','post','建立專案','Project','ProjectCreate')
op('/api/projects/{id}','get','取得專案','Project')
op('/api/projects/{id}','patch','更新或歸檔專案','Project','ProjectPatch')
op('/api/projects/{id}','delete','將專案整批移至回收桶','Record','RevisionInput')
op('/api/projects/{id}/requirements','get','分頁列出專案需求','RequirementPage',params=pagination()+[query('q'),STATE])
op('/api/projects/{id}/requirements','post','建立需求','Requirement','RequirementCreate')
op('/api/projects/{id}/manuals','get','讀取多本手冊、巢狀章節及一般文件導航','ManualLibrary')
op('/api/projects/{id}/manuals','post','以CAS建立或儲存完整手冊樹與順序','ManualLibrary','ManualLibraryInput',description='使用專案鎖、CSRF、冪等鍵及整棵樹revision；文件ID與原閱讀網址保持不變。')
op('/api/projects/{id}/manuals/{nodeId}','delete','將手冊或章節導航分支移至回收桶','ManualLibrary','ManualRevisionInput',description='revision為手冊樹revision；只回收導航，不刪除實際文件。還原與永久清除使用既有回收桶路由。')
op('/api/requirements/{id}','get','取得需求及最近文件','Requirement')
op('/api/requirements/{id}','patch','更新或歸檔需求','Requirement','RequirementPatch')
op('/api/requirements/{id}','delete','將需求及文件整批回收','Record','RevisionInput')
for parent,label in [('projects','一般文件'),('requirements','需求文件')]:
    op('/api/'+parent+'/{id}/documents','get','分頁列出'+label,'DocumentPage',params=pagination()+[query('q'),query('type'),STATE],description='projects 入口僅含直接隸屬專案的一般文件，不混入需求文件。')
    op('/api/'+parent+'/{id}/documents','post','匯入'+label+'草稿','Draft','DocumentUpload',mime='multipart/form-data',errors=['413','429','507'])
    op('/api/'+parent+'/{id}/pages','post','儲存不可變富文字草稿','Draft','PageInput',errors=['413','429','507'])
op('/api/documents/{id}','get','取得文件及最近 100 個版本','Document')
op('/api/documents/{id}','patch','修改文件中繼資料','Document','DocumentPatch')
op('/api/documents/{id}','delete','回收一般文件及版本','Record','RevisionInput',description='需求文件不可個別刪除；請操作需求回收入口。')
op('/api/documents/{id}/versions','get','分頁取得完整版本歷史','VersionPage',params=pagination())
op('/api/documents/{id}/restore','post','將歷史版本另存為新發布版本','Version','RestoreVersionInput')
op('/api/versions/{id}','get','取得版本中繼資料','Version')
op('/api/versions/{id}','delete','回收尚未發布的草稿','Record','RevisionInput',description='已發布版本不可單獨刪除。')
op('/api/versions/{id}/content','get','取得安全閱讀解析結果','Analysis')
op('/api/versions/{id}/editable','get','取得文字或富文字編輯來源','Editable',errors=['413','429'],description='HTML 不支援轉成編輯來源，回 422。')
preview=op('/api/versions/{id}/preview','get','取得 HTML 隔離原貌','',result_mime='text/html',description='僅 HTML 原件；用 sandbox="" iframe。不得放寬文件腳本或同來源權限。')
preview['responses']['200']['content']['text/html']['schema']=string()
preview['responses']['200']['headers']['Content-Security-Policy']={'schema':string(),'description':"sandbox; default-src 'none'; img-src data: 'self'; style-src 'unsafe-inline'; font-src 'none'; frame-ancestors 'self'"}
download=op('/api/versions/{id}/download','get','下載原始文件',string(format='binary'),result_mime='application/octet-stream');download['responses']['200']['headers']['Content-Disposition']={'schema':string(),'description':'attachment；使用安全檔名，不直接公開私有物件路徑。'}
op('/api/versions/{id}/publish','post','以 CAS 發布草稿','Version','PublishInput')
op('/api/issues/{id}/attachments','post','上傳問題單專屬截圖','Attachment','IssueAttachmentUpload',mime='multipart/form-data',errors=['413','429','507'])
op('/api/projects/{id}/attachments','post','上傳並驗證本地圖片','Attachment','AttachmentUpload',mime='multipart/form-data',errors=['413','429','507'])
attachment=op('/api/attachments/{id}/content','get','讀取有效附件內容',string(format='binary'),result_mime='image/png',description='依實際輸出 MIME 回應；全部引用回收後不再可讀。')
attachment['responses']['200']['content']={mime:{'schema':string(format='binary')} for mime in ['image/png','image/jpeg','image/gif']}
attachment['responses']['200']['headers'].update({'Content-Disposition':{'schema':string(),'description':'inline；安全檔名。'},'Content-Security-Policy':{'schema':{'const':"default-src 'none'; sandbox"}}})
op('/api/people','get','取得人員名冊','PersonPage',params=pagination(100))
op('/api/people','post','新增名冊人員','Person','PersonCreate')
op('/api/people/{id}','patch','改名或停用名冊人員','Person','PersonPatch')
op('/api/leaves','get','分頁列出請假單','LeavePage',params=pagination(25)+[query('personId'),query('status'),query('search')])
op('/api/leaves','post','送出假單並連動代理與通知','Leave','LeaveCreate')
op('/api/leaves/{id}','get','取得請假單','Leave')
op('/api/leaves/{id}','patch','修改假單並連動代理與通知','Leave','LeavePatch')
op('/api/leaves/{id}','delete','回收假單及連動代理','Record','RevisionInput')
op('/api/leaves/{id}/cancel','post','取消假單及連動代理並通知','Leave','RevisionInput')
op('/api/leaves/{id}/history','get','讀取請假單修訂歷程','History')
op('/api/contacts','get','查詢目前有效聯絡人','CurrentContacts',params=[query('projectId',ID),query('scope',string())])
op('/api/versions/{id}/comments','get','分頁列出版本討論','CommentPage',params=pagination(100))
op('/api/versions/{id}/comments','post','新增討論或回覆','Comment','CommentCreate')
op('/api/comments/{id}','patch','修改討論或結論狀態','Comment','CommentPatch')
op('/api/comments/{id}','delete','將討論移至回收桶','Record','RevisionInput')
for parent in ['projects','requirements']:
    op('/api/'+parent+'/{id}/links','get','取得一般外部連結','LinkPage',params=pagination(100))
    op('/api/'+parent+'/{id}/links','post','建立 HTTPS 外部連結','Link','LinkCreate')
op('/api/links/{id}','patch','修改一般外部連結','Link','LinkPatch')
op('/api/links/{id}','delete','回收外部連結','Record','RevisionInput')
op('/api/projects/{id}/api-workspace','get','取得 ApiFlow 多入口設定或未設定狀態','WorkspaceResult')
for method in ['post','patch']: op('/api/projects/{id}/api-workspace',method,'設定 ApiFlow 入口集合與預設入口','ApiWorkspace','WorkspaceInput')
op('/api/projects/{id}/api-workspace','delete','回收整個 ApiFlow 工作區入口設定','Record','RevisionInput')
op('/api/trash','get','分頁列出可還原根項目','RecordPage',params=pagination()+[query('projectId')],description='同一批回收的子資料隨父層操作；不重複列出。已退役任務及任務留言不列出，也不得經批次還原重新啟用。沒有 TTL 自動永久清除。')
op('/api/trash/{id}/restore','post','還原回收資料與有效關聯','Record','RevisionInput',description='先還原父層；唯一值、代理時段或引用衝突回 409。帳密還原保持停用。')
op('/api/trash/{id}/purge','post','明確確認永久清除','Purged','ConfirmedRevisionInput',description='保留必要去重墓碑；仍有引用的圖片不直接刪除，無引用物件排入清理工作。')
op('/api/reports/days','get','依日期分頁列出日報','ReportDayPage',params=pagination(25)+[query('projectId'),query('search',description='只比對今日完成 completed 與明日預計 nextPlan；不比對已隱藏欄位或退役任務資料。'),query('personId'),query('date',string(format='date'))],description='先依 projectId/personId/date/search 篩選有效或封存日報，再按日期分組並分頁；日期新到舊，同一天不會被日報筆數的分頁切開。空白日期不列為一個日期群組。只讀，不改日報。')
for collection,name,fields,required in TEAM:
    route='/api/'+collection
    params=pagination(50)+[query('projectId'),query('search',description='只比對 completed/nextPlan，不使用 q，也不搜尋隱藏或退役欄位。' if collection=='reports' else '比對版本號、更新主旨與更新內容，不使用 q。' if collection=='releases' else '比對 title/name，不使用 q。'),query('personId'),query('assigneeId'),query('date',string(format='date')),query('status')]
    op(route,'get','分頁列出'+name,name+'Page',params=params,description='日報詳細列表仍按回報筆數分頁，依 updatedAt 由新到舊及 ID 排序；以 date 開啟日期群組時仍可分頁讀取所有成員。搜尋只比對 completed/nextPlan。' if collection=='reports' else '共用篩選直接比對對應欄位；問題承辦人使用 assigneeId。')
    op(route,'post','建立'+name,name,name+'Create')
    op(route+'/{id}','get','取得'+name,name)
    op(route+'/{id}','patch','以 revision 修訂'+name,name,name+'Patch')
    op(route+'/{id}','delete','回收'+name,'Record','RevisionInput')
    op(route+'/{id}/history','get','讀取最近 200 筆修訂','History')
op('/api/credentials','get','分頁列出可使用帳號中繼資料與金鑰設定狀態','CredentialPage',params=pagination(50)+[query('projectId'),query('environmentId'),query('search')],description='支援依專案、所屬環境及關鍵字（名稱、身分權限、登入網址或環境名稱）篩選。')
op('/api/credentials','post','建立加密專案帳密','Credential','CredentialCreate')
op('/api/credentials/{id}','get','取得帳密中繼資料（不含秘密）','Credential')
op('/api/credentials/{id}','patch','修改帳密中繼資料或秘密','Credential','CredentialPatch')
op('/api/credentials/{id}','delete','回收帳密','Record','RevisionInput')
op('/api/credentials/{id}/enable','post','確認後重新啟用帳密','Credential','ConfirmedRevisionInput')
reveal=op('/api/credentials/{id}/reveal','post','明確揭露帳密','CredentialSecret',obj({}),body_required=False)
reveal['x-idempotency']='要求有效 client/key 格式，但秘密不進冪等回應快取；每次揭露皆重新檢查並記錄稽核。'
reveal['responses']['200']['headers']['Cache-Control']={'schema':string(),'description':'no-store, private；不得寫入 localStorage、持久狀態或診斷紀錄。'}
ai_preview=op('/api/ai-reviews/preview','post','預覽 AI 送審內容與目的地','AIReviewPreview','AIReviewPreviewInput',mutation=False);ai_preview['parameters']=[ORIGIN,CSRF];ai_preview['x-idempotency']='唯讀 POST；不執行 RequestContext 或外部 AI 請求。'
op('/api/ai-reviews','post','確認快照後建立 AI 初檢','AIReview','AIReviewCreate',errors=['429'])
op('/api/ai-reviews/{id}','get','取得 AI 初檢狀態與建議','AIReview')
op('/api/ai-reviews/{id}/cancel','post','取消排隊或執行中的 AI 初檢','AIReview','RevisionInput')
incident=op('/api/integrations/signal-harbor/incidents','post','接收 SignalHarbor 專用 incident','IncidentResult','IncidentInput',mutation=False,errors=['401','409'])
incident['security']=[{'SignalBearer':[]}];incident['description']='此專用服務入口免 CSRF 與 client/key。仍限制 Host；若帶 Origin 必須符合 PUBLIC_ORIGIN。來源版本單調更新，不能冒用網站自選人員作 Matrix 已驗證身分。';incident['x-idempotency']='以正規化為小寫的 sourceInstanceId + incidentId + sourceRevision 與 payload hash 去重；不使用 Idempotency-Key。'

contract={'openapi':'3.1.0','info':{'title':'DocHarbor 前後端契約','version':'1.0.0','description':'依目前Java Controller與狀態規則核對。免登入；人員自選且未驗證。業務寫入使用CSRF、UUID與冪等鍵、CAS。/api/me提供容量，/api/backup-config提供有界專案文件JSON備份限制。整站備份、通用事件接收與登入不提供網站路由。'},'servers':[{'url':'/'}],'security':[],'paths':P,'components':{'schemas':S,'responses':responses,'securitySchemes':{'SignalBearer':{'type':'http','scheme':'bearer','description':'只用於SignalHarbor專用同步，依sourceInstanceId對應部署token。'}}}}
(ROOT/'openapi.yaml').write_text(json.dumps(contract,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
print(f'已產出 {len(P)} 個路徑、{sum(len(v) for v in P.values())} 個操作、{len(S)} 個 schema。')
