USE MovieTicketDB;
GO

-- Announcements written by the admin, who has received them by email, and who agreed to receive advertising.
-- Run this before deploying the version that uses it. Safe to run again: it only creates what is missing.
IF OBJECT_ID('dbo.Announcements', 'U') IS NULL
CREATE TABLE dbo.Announcements (
    AnnouncementID INT IDENTITY(1,1) NOT NULL,
    Kind VARCHAR(10) NOT NULL,
    Title NVARCHAR(100) NOT NULL,
    Body NVARCHAR(4000) NOT NULL,
    ImageUrl VARCHAR(500) NULL,
    LinkPath VARCHAR(200) NULL,
    OnWeb BIT NOT NULL,
    WebUntil DATE NULL,
    ByEmail BIT NOT NULL,
    Audience VARCHAR(10) NOT NULL,
    Status VARCHAR(10) NOT NULL,
    SendAtUtc DATETIME2(7) NULL,
    PublishedAtUtc DATETIME2(7) NULL,
    CreatedAtUtc DATETIME2(7) NOT NULL,
    CreatedByUserID INT NOT NULL,
    CONSTRAINT PK_Announcements PRIMARY KEY (AnnouncementID),
    CONSTRAINT FK_Announcements_Users FOREIGN KEY (CreatedByUserID) REFERENCES dbo.Users(UserID),
    CONSTRAINT CK_Announcements_Kind CHECK (Kind IN ('EVENT','SERVICE')),
    CONSTRAINT CK_Announcements_Audience CHECK (Audience IN ('ALL','BUYERS')),
    CONSTRAINT CK_Announcements_Status CHECK (Status IN ('DRAFT','SCHEDULED','SENDING','DONE','STOPPED')),
    INDEX IX_Announcements_Status_SendAtUtc (Status, SendAtUtc)
);
GO

-- One row for each person, so that nobody receives an announcement twice.
IF OBJECT_ID('dbo.AnnouncementRecipients', 'U') IS NULL
CREATE TABLE dbo.AnnouncementRecipients (
    AnnouncementID INT NOT NULL,
    UserID INT NOT NULL,
    Status VARCHAR(10) NOT NULL,
    UpdatedAtUtc DATETIME2(7) NOT NULL,
    CONSTRAINT PK_AnnouncementRecipients PRIMARY KEY (AnnouncementID, UserID),
    CONSTRAINT FK_AnnouncementRecipients_Announcements FOREIGN KEY (AnnouncementID) REFERENCES dbo.Announcements(AnnouncementID),
    CONSTRAINT FK_AnnouncementRecipients_Users FOREIGN KEY (UserID) REFERENCES dbo.Users(UserID),
    CONSTRAINT CK_AnnouncementRecipients_Status CHECK (Status IN ('PENDING','SENDING','SENT','FAILED','SKIPPED')),
    INDEX IX_AnnouncementRecipients_Status_UpdatedAtUtc (Status, UpdatedAtUtc)
);
GO

-- No row: never asked, which counts as no. Kept after a withdrawal as a record of both dates.
IF OBJECT_ID('dbo.MarketingConsents', 'U') IS NULL
CREATE TABLE dbo.MarketingConsents (
    UserID INT NOT NULL,
    ConsentedAtUtc DATETIME2(7) NOT NULL,
    WithdrawnAtUtc DATETIME2(7) NULL,
    CONSTRAINT PK_MarketingConsents PRIMARY KEY (UserID),
    CONSTRAINT FK_MarketingConsents_Users FOREIGN KEY (UserID) REFERENCES dbo.Users(UserID)
);
GO
