/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { AuthInfo, ErrorInfo } from './message-common.interface';
import { AssistantEvent, AssistantSendMessage } from './message-assistant.interface';
import {
  CheckpointNote,
  CloneNote,
  CollaborativeModeStatus,
  ConvertNote,
  ConvertedNote,
  DeleteNote,
  EditorSettingReceived,
  EditorSettingSend,
  FolderRename,
  GetInterpreterBindings,
  GetNode,
  ImportNote,
  ImportNoteReceived,
  ListRevision,
  ListRevisionHistory,
  MoveFolderToTrash,
  MoveNoteToTrash,
  NewNote,
  NewNoteReceived,
  Note,
  NotesInfo,
  NoteRename,
  NoteRevision,
  NoteRevisionForCompare,
  NoteRevisionForCompareReceived,
  NoteRunningStatus,
  NoteUpdate,
  NoteUpdated,
  ParagraphAdded,
  ParagraphMoved,
  ReloadNote,
  RemoveFolder,
  RemoveNoteForms,
  RestoreFolder,
  RestoreNote,
  SaveInterpreterBindings,
  SaveNoteFormsReceived,
  SaveNoteFormsSend,
  SetNoteRevision,
  SetNoteRevisionStatus,
  UpdateParagraph,
  UpdatePersonalizedMode
} from './message-notebook.interface';
import {
  AngularObjectClientBind,
  AngularObjectClientUnbind,
  AngularObjectRemove,
  AngularObjectUpdate,
  AngularObjectUpdated,
  CancelAllParagraphs,
  CancelParagraph,
  CommitParagraph,
  Completion,
  CompletionReceived,
  CopyParagraph,
  InsertParagraph,
  MoveParagraph,
  ParagraphAppendOutput,
  ParagraphClearAllOutput,
  ParagraphClearOutput,
  ParagraphRemove,
  ParagraphRemoved,
  ParagraphStatus,
  ParagraphUpdateOutput,
  GetParagraph,
  ParasInfo,
  PatchParagraphReceived,
  PatchParagraphSend,
  Progress,
  RunAllParagraphs,
  RunParagraph
} from './message-paragraph.interface';

import { JobManagerDisabled, ListNoteJobs, ListUpdateNoteJobs } from './message-job.interface';

import { InterpreterBindings, InterpreterSetting } from './message-interpreter.interface';
import { OP } from './message-operator.interface';

export type MessageDataTypeMap = MessageSendDataTypeMap | MessageReceiveDataTypeMap;

export interface MessageReceiveDataTypeMap {
  [OP.GET_PARAGRAPH]: { text?: string };
  [OP.ASSISTANT_EVENT]: AssistantEvent;
  [OP.COMPLETION_LIST]: CompletionReceived;
  [OP.NOTES_INFO]: NotesInfo;
  [OP.NOTE]: Note;
  [OP.CONVERTED_NOTE_NBFORMAT]: ConvertedNote;
  [OP.NOTE_REVISION]: NoteRevision;
  [OP.ERROR_INFO]: ErrorInfo;
  [OP.SESSION_LOGOUT]: ErrorInfo;
  [OP.LIST_NOTE_JOBS]: ListNoteJobs;
  [OP.LIST_UPDATE_NOTE_JOBS]: ListUpdateNoteJobs;
  [OP.JOB_MANAGER_DISABLED]: JobManagerDisabled;
  [OP.INTERPRETER_SETTINGS]: InterpreterSetting;
  [OP.LIST_REVISION_HISTORY]: ListRevision;
  [OP.INTERPRETER_BINDINGS]: InterpreterBindings;
  [OP.COLLABORATIVE_MODE_STATUS]: CollaborativeModeStatus;
  [OP.SET_NOTE_REVISION]: SetNoteRevisionStatus;
  [OP.PARAGRAPH_ADDED]: ParagraphAdded;
  [OP.NOTE_RUNNING_STATUS]: NoteRunningStatus;
  [OP.NEW_NOTE]: NewNoteReceived;
  [OP.IMPORT_NOTE]: ImportNoteReceived;
  [OP.SAVE_NOTE_FORMS]: SaveNoteFormsSend;
  [OP.PARAGRAPH]: UpdateParagraph;
  [OP.PARAGRAPH_APPEND_OUTPUT]: ParagraphAppendOutput;
  [OP.PARAGRAPH_UPDATE_OUTPUT]: ParagraphUpdateOutput;
  [OP.PATCH_PARAGRAPH]: PatchParagraphReceived;
  [OP.PARAGRAPH_REMOVED]: ParagraphRemoved;
  [OP.EDITOR_SETTING]: EditorSettingReceived;
  [OP.PROGRESS]: Progress;
  [OP.PARAGRAPH_STATUS]: ParagraphStatus;
  [OP.PARAGRAPH_MOVED]: ParagraphMoved;
  [OP.AUTH_INFO]: AuthInfo;
  [OP.NOTE_UPDATED]: NoteUpdated;
  [OP.ANGULAR_OBJECT_UPDATE]: AngularObjectUpdate;
  [OP.ANGULAR_OBJECT_REMOVE]: AngularObjectRemove;
  [OP.PARAS_INFO]: ParasInfo;
  [OP.NOTE_REVISION_FOR_COMPARE]: NoteRevisionForCompareReceived;
}

export interface MessageSendDataTypeMap {
  [OP.ASSISTANT_SEND_MESSAGE]: AssistantSendMessage;
  [OP.PING]: undefined;
  [OP.LIST_NOTES]: undefined;
  [OP.GET_HOME_NOTE]: undefined;
  [OP.RESTORE_ALL]: undefined;
  [OP.EMPTY_TRASH]: undefined;
  [OP.RELOAD_NOTES_FROM_REPO]: undefined;
  [OP.RELOAD_NOTE]: ReloadNote;
  [OP.GET_NOTE]: GetNode;
  [OP.NEW_NOTE]: NewNote;
  [OP.MOVE_NOTE_TO_TRASH]: MoveNoteToTrash;
  [OP.MOVE_FOLDER_TO_TRASH]: MoveFolderToTrash;
  [OP.RESTORE_NOTE]: RestoreNote;
  [OP.RESTORE_FOLDER]: RestoreFolder;
  [OP.REMOVE_FOLDER]: RemoveFolder;
  [OP.DEL_NOTE]: DeleteNote;
  [OP.CLONE_NOTE]: CloneNote;
  [OP.CONVERT_NOTE_NBFORMAT]: ConvertNote;
  [OP.NOTE_UPDATE]: NoteUpdate;
  [OP.UPDATE_PERSONALIZED_MODE]: UpdatePersonalizedMode;
  [OP.NOTE_RENAME]: NoteRename;
  [OP.FOLDER_RENAME]: FolderRename;
  [OP.MOVE_PARAGRAPH]: MoveParagraph;
  [OP.INSERT_PARAGRAPH]: InsertParagraph;
  [OP.COPY_PARAGRAPH]: CopyParagraph;
  [OP.ANGULAR_OBJECT_UPDATED]: AngularObjectUpdated;
  [OP.ANGULAR_OBJECT_CLIENT_BIND]: AngularObjectClientBind;
  [OP.ANGULAR_OBJECT_CLIENT_UNBIND]: AngularObjectClientUnbind;
  [OP.CANCEL_PARAGRAPH]: CancelParagraph;
  [OP.RUN_PARAGRAPH]: RunParagraph;
  [OP.RUN_ALL_PARAGRAPHS]: RunAllParagraphs;
  [OP.CANCEL_ALL_PARAGRAPHS]: CancelAllParagraphs;
  [OP.PARAGRAPH_REMOVE]: ParagraphRemove;
  [OP.PARAGRAPH_CLEAR_OUTPUT]: ParagraphClearOutput;
  [OP.PARAGRAPH_CLEAR_ALL_OUTPUT]: ParagraphClearAllOutput;
  [OP.COMPLETION]: Completion;
  [OP.COMMIT_PARAGRAPH]: CommitParagraph;
  [OP.PATCH_PARAGRAPH]: PatchParagraphSend;
  [OP.GET_PARAGRAPH]: GetParagraph;
  [OP.IMPORT_NOTE]: ImportNote;
  [OP.CHECKPOINT_NOTE]: CheckpointNote;
  [OP.SET_NOTE_REVISION]: SetNoteRevision;
  [OP.LIST_REVISION_HISTORY]: ListRevisionHistory;
  [OP.NOTE_REVISION]: NoteRevision;
  [OP.NOTE_REVISION_FOR_COMPARE]: NoteRevisionForCompare;
  [OP.EDITOR_SETTING]: EditorSettingSend;
  [OP.LIST_NOTE_JOBS]: undefined;
  [OP.UNSUBSCRIBE_UPDATE_NOTE_JOBS]: undefined;
  [OP.GET_INTERPRETER_BINDINGS]: GetInterpreterBindings;
  [OP.SAVE_INTERPRETER_BINDINGS]: SaveInterpreterBindings;
  [OP.GET_INTERPRETER_SETTINGS]: undefined;
  [OP.SAVE_NOTE_FORMS]: SaveNoteFormsReceived;
  [OP.REMOVE_NOTE_FORMS]: RemoveNoteForms;
}
