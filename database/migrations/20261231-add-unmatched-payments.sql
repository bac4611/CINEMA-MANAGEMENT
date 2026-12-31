USE MovieTicketDB;
GO

-- Money received by bank transfer that did not become tickets. Run this before deploying the version that uses it.
-- Safe to run again: it only creates the table when it is missing.
IF OBJECT_ID('dbo.UnmatchedPayments', 'U') IS NULL
CREATE TABLE dbo.UnmatchedPayments (
    UnmatchedPaymentID INT IDENTITY(1,1) NOT NULL,
    SePayTransactionID BIGINT NOT NULL,
    PaymentIntentID INT NULL,
    Amount DECIMAL(18,2) NOT NULL,
    Reason VARCHAR(20) NOT NULL,
    TransferContent NVARCHAR(MAX) NULL,
    BankReferenceCode NVARCHAR(255) NULL,
    ReceivedAtUtc DATETIME2(7) NOT NULL,
    ResolvedAtUtc DATETIME2(7) NULL,
    ResolvedByUserID INT NULL,
    ResolutionNote NVARCHAR(300) NULL,
    CONSTRAINT PK_UnmatchedPayments PRIMARY KEY (UnmatchedPaymentID),
    CONSTRAINT UQ_UnmatchedPayments_SePayTransactionID UNIQUE (SePayTransactionID),
    CONSTRAINT FK_UnmatchedPayments_PaymentIntents FOREIGN KEY (PaymentIntentID) REFERENCES dbo.PaymentIntents(PaymentIntentID),
    CONSTRAINT FK_UnmatchedPayments_Users FOREIGN KEY (ResolvedByUserID) REFERENCES dbo.Users(UserID),
    CONSTRAINT CK_UnmatchedPayments_Reason CHECK (Reason IN
        ('NO_CODE','WRONG_AMOUNT','LATE','DUPLICATE','NOT_BOOKED')),
    INDEX IX_UnmatchedPayments_ResolvedAtUtc (ResolvedAtUtc, ReceivedAtUtc)
);
GO
