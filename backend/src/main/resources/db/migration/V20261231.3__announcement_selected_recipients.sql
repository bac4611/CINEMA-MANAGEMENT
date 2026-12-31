-- The admin can choose single accounts; they are saved in AnnouncementRecipients together with the draft.
IF OBJECT_ID('dbo.CK_Announcements_Audience', 'C') IS NOT NULL
    ALTER TABLE dbo.Announcements DROP CONSTRAINT CK_Announcements_Audience;
GO

ALTER TABLE dbo.Announcements WITH CHECK ADD CONSTRAINT CK_Announcements_Audience
    CHECK (Audience IN ('ALL','BUYERS','SELECTED'));
GO
